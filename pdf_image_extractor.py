# -*- coding: utf-8 -*-
"""PDF 图片提取器：扫描程序所在文件夹中的 PDF，把其中的图片导出到 imageoutput。"""

from __future__ import annotations

import argparse
import ctypes
import json
import os
import queue
import re
import sys
import threading
import time
import traceback
from pathlib import Path
from typing import Callable, Optional

import pymupdf

APP_NAME = "PDF 图片提取器"
APP_VERSION = "1.0.0"
OUTPUT_DIR_NAME = "imageoutput"
MAX_RENDER_SIDE = 6000.0

LogCallback = Callable[[str, str], None]
ProgressCallback = Callable[[int, int, str, int, int, int, int], None]
PhaseCallback = Callable[[str], None]


class PdfExtractorError(Exception):
    """可展示给用户的提取错误。"""


class PasswordError(PdfExtractorError):
    """PDF 密码不正确。"""


def get_app_dir() -> Path:
    """返回 exe（打包后）或脚本所在目录。"""
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent
    return Path(__file__).resolve().parent


def resource_path(relative: str) -> Path:
    """返回 PyInstaller 单文件模式或开发模式下的资源路径。"""
    base = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
    return base / relative


def shorten_path(path: Path, max_chars: int = 56) -> str:
    text = str(path)
    if len(text) <= max_chars:
        return text
    keep = max_chars - 1
    head = keep // 2
    tail = keep - head
    return text[:head] + "…" + text[-tail:]


def short_error(exc: BaseException, limit: int = 180) -> str:
    text = " ".join(str(exc).split()) or exc.__class__.__name__
    return text if len(text) <= limit else text[: limit - 1] + "…"


def find_pdfs(folder: Path) -> list[Path]:
    """只扫描程序所在文件夹的顶层 PDF，不递归子文件夹。"""
    found: list[Path] = []
    try:
        entries = list(folder.iterdir())
    except OSError:
        return found
    for item in entries:
        try:
            if (
                item.is_file()
                and item.suffix.lower() == ".pdf"
                and not item.name.startswith("~$")
                and not item.name.startswith(".")
            ):
                found.append(item)
        except OSError:
            continue
    found.sort(key=lambda p: (p.name.casefold(), p.name))
    return found


_INVALID_FILENAME = re.compile(r'[<>:"/\\|?*\x00-\x1f]')
_RESERVED_NAMES = {
    "CON", "PRN", "AUX", "NUL",
    *(f"COM{i}" for i in range(1, 10)),
    *(f"LPT{i}" for i in range(1, 10)),
}


def safe_stem(name: str, max_len: int = 72) -> str:
    cleaned = _INVALID_FILENAME.sub("_", name).strip().rstrip(". ")
    if not cleaned:
        cleaned = "document"
    if cleaned.upper() in _RESERVED_NAMES:
        cleaned = cleaned + "_"
    if len(cleaned) > max_len:
        cleaned = cleaned[:max_len].rstrip(". ")
    return cleaned or "document"


def open_pdf(path: Path, password: str) -> "pymupdf.Document":
    try:
        doc = pymupdf.open(str(path))
    except Exception as exc:  # noqa: BLE001 - 文件损坏时 PyMuPDF 可能抛出多种异常
        raise PdfExtractorError(f"无法打开文件（{short_error(exc)}）") from exc

    if doc.needs_pass:
        try:
            ok = doc.authenticate(password)
        except Exception as exc:  # noqa: BLE001
            doc.close()
            raise PdfExtractorError(f"密码校验失败（{short_error(exc)}）") from exc
        if not ok:
            doc.close()
            raise PasswordError("密码不正确")
    return doc


def atomic_write_bytes(target: Path, data: bytes) -> None:
    tmp = target.with_name(target.name + ".tmp")
    try:
        tmp.write_bytes(data)
        os.replace(tmp, target)
    finally:
        try:
            if tmp.exists():
                tmp.unlink()
        except OSError:
            pass


def save_pixmap_atomic(pix: "pymupdf.Pixmap", target: Path) -> None:
    tmp = target.with_name(f"{target.stem}.tmp{target.suffix}")
    try:
        pix.save(str(tmp))
        os.replace(tmp, target)
    finally:
        try:
            if tmp.exists():
                tmp.unlink()
        except OSError:
            pass


def _opaque_mask_pixmap(doc: "pymupdf.Document", smask: int, width: int, height: int):
    """返回需要应用到图像上的透明蒙版；全不透明或不可用时返回 None。"""
    if not smask:
        return None
    try:
        mask = pymupdf.Pixmap(doc, smask)
        if mask.width != width or mask.height != height or mask.n != 1:
            return None
        samples = mask.samples
        if not samples or samples.count(255) == len(samples):
            return None
        return mask
    except Exception:  # noqa: BLE001
        return None


def extract_one_image(doc: "pymupdf.Document", xref: int, smask: int, target_base: Path) -> Path:
    """提取一个图片 XObject。

    - 无透明蒙版的 JPEG / PNG 直接写原始字节，避免二次压缩；
    - CMYK、JPEG 2000、JBIG2 等格式转成 PNG；
    - 真正有透明区域的 SMask 会合并为 RGBA PNG。
    """
    info = doc.extract_image(xref)
    if not info or not info.get("image"):
        raise PdfExtractorError("PDF 中没有可读取的图像数据")

    ext = str(info.get("ext") or "").lower()
    colorspace = int(info.get("colorspace") or 0)
    width = int(info.get("width") or 0)
    height = int(info.get("height") or 0)
    mask_pix = _opaque_mask_pixmap(doc, int(smask or 0), width, height)

    if mask_pix is None:
        if ext in ("jpg", "jpeg") and colorspace in (1, 3):
            target = target_base.with_suffix(".jpg")
            atomic_write_bytes(target, info["image"])
            return target
        if ext == "png":
            target = target_base.with_suffix(".png")
            atomic_write_bytes(target, info["image"])
            return target

    pix = pymupdf.Pixmap(doc, xref)
    if pix.colorspace is not None and pix.colorspace.n not in (1, 3):
        pix = pymupdf.Pixmap(pymupdf.csRGB, pix)

    if mask_pix is not None:
        try:
            if not pix.alpha and mask_pix.width == pix.width and mask_pix.height == pix.height:
                pix = pymupdf.Pixmap(pix, mask_pix)
        except Exception:  # noqa: BLE001 - 蒙版异常时至少保留基础图像
            pass
        finally:
            del mask_pix

    target = target_base.with_suffix(".png")
    save_pixmap_atomic(pix, target)
    return target


def render_page_to_png(page: "pymupdf.Page", target: Path) -> None:
    """没有嵌入图像的页面兜底：按页面渲染成 PNG。"""
    rect = page.rect
    longest = max(float(rect.width), float(rect.height), 1.0)
    zoom = min(2.0, MAX_RENDER_SIDE / longest)
    zoom = max(zoom, 0.05)
    pix = page.get_pixmap(matrix=pymupdf.Matrix(zoom, zoom), alpha=False)
    save_pixmap_atomic(pix, target)


def extract_all(
    pdfs: list[Path],
    password: str,
    output_dir: Path,
    stop_event: Optional[threading.Event] = None,
    on_log: Optional[LogCallback] = None,
    on_progress: Optional[ProgressCallback] = None,
    on_phase: Optional[PhaseCallback] = None,
) -> dict:
    """执行完整提取流程，返回可序列化的报告。"""
    started = time.monotonic()
    stop_event = stop_event or threading.Event()

    def log(message: str, level: str = "info") -> None:
        if on_log:
            on_log(message, level)

    def phase(message: str) -> None:
        if on_phase:
            on_phase(message)

    report: dict = {
        "ok": False,
        "cancelled": False,
        "total_pdfs": len(pdfs),
        "successful_pdfs": 0,
        "failed_pdfs": [],
        "exported_images": 0,
        "rendered_pages": 0,
        "failed_images": 0,
        "warnings": [],
        "output_dir": str(output_dir),
        "duration_seconds": 0.0,
    }

    def finalize() -> dict:
        report["duration_seconds"] = round(time.monotonic() - started, 3)
        report["failed_pdf_count"] = len(report["failed_pdfs"])
        for key in ("exported_images", "rendered_pages", "failed_images", "successful_pdfs"):
            report[key] = int(report[key])
        report["ok"] = (
            bool(pdfs)
            and not report["cancelled"]
            and len(report["failed_pdfs"]) == 0
            and report["failed_images"] == 0
        )
        return report

    if not pdfs:
        report["warnings"].append("程序所在文件夹中没有找到 PDF 文件")
        return finalize()

    try:
        output_dir.mkdir(parents=True, exist_ok=True)
    except OSError as exc:
        report["failed_pdfs"] = [{"file": "", "error": f"无法创建输出文件夹：{short_error(exc)}"}]
        log(f"✗ 无法创建输出文件夹：{short_error(exc)}", "error")
        return finalize()

    # 第一阶段：校验密码、读取页数，统计总进度。
    phase("正在检查密码与页数…")
    log(f"正在检查 {len(pdfs)} 个 PDF 的密码和页数…", "info")
    jobs: list[tuple[Path, int]] = []
    for pdf in pdfs:
        if stop_event.is_set():
            break
        doc = None
        try:
            doc = open_pdf(pdf, password)
            jobs.append((pdf, int(doc.page_count)))
        except Exception as exc:  # noqa: BLE001
            message = short_error(exc)
            report["failed_pdfs"].append({"file": pdf.name, "error": message})
            log(f"✗ {pdf.name}：{message}", "error")
        finally:
            if doc is not None:
                try:
                    doc.close()
                except Exception:  # noqa: BLE001
                    pass

    if stop_event.is_set():
        report["cancelled"] = True
        log("已取消。", "warn")
        return finalize()

    if jobs:
        total_pages = sum(pages for _, pages in jobs)
        log(
            f"密码校验完成：{len(jobs)}/{len(pdfs)} 个 PDF 可处理，共 {total_pages} 页。",
            "ok" if len(jobs) == len(pdfs) else "warn",
        )
    else:
        total_pages = 0
        log("没有可处理的 PDF。", "error")
        return finalize()

    # 第二阶段：逐页提取图片。
    phase("准备开始提取…")
    done_pages = 0
    job_total = len(jobs)

    for job_index, (pdf, page_count) in enumerate(jobs, 1):
        if stop_event.is_set():
            report["cancelled"] = True
            break

        log(f"[{job_index}/{job_total}] {pdf.name}（{page_count} 页）", "info")
        doc = None
        pdf_images = 0
        pdf_failed = 0
        pdf_errors_before = len(report["failed_pdfs"])
        try:
            doc = open_pdf(pdf, password)
            prefix = safe_stem(pdf.stem)
            seen_xrefs: set[int] = set()
            pdf_completed = True

            for page_index in range(page_count):
                if stop_event.is_set():
                    report["cancelled"] = True
                    pdf_completed = False
                    break

                page_number = page_index + 1
                page = None
                try:
                    page = doc[page_index]
                    images = page.get_images(full=True)
                except Exception as exc:  # noqa: BLE001
                    message = f"{pdf.name} 第 {page_number} 页读取失败：{short_error(exc)}"
                    report["warnings"].append(message)
                    report["failed_images"] += 1
                    pdf_failed += 1
                    log(f"    ⚠ {message}", "warn")
                    images = None

                if images is not None:
                    image_index = 0
                    for image_info in images:
                        if stop_event.is_set():
                            report["cancelled"] = True
                            pdf_completed = False
                            break
                        try:
                            xref = int(image_info[0])
                            smask = int(image_info[1] or 0)
                        except Exception:  # noqa: BLE001
                            pdf_failed += 1
                            report["failed_images"] += 1
                            continue
                        if xref in seen_xrefs:
                            continue
                        seen_xrefs.add(xref)
                        image_index += 1
                        target_base = output_dir / f"{prefix}_p{page_number:04d}_{image_index:02d}"
                        try:
                            extract_one_image(doc, xref, smask, target_base)
                            pdf_images += 1
                            report["exported_images"] += 1
                        except Exception as exc:  # noqa: BLE001
                            pdf_failed += 1
                            report["failed_images"] += 1
                            message = (
                                f"{pdf.name} 第 {page_number} 页第 {image_index} 张图片提取失败："
                                f"{short_error(exc)}"
                            )
                            report["warnings"].append(message)
                            log(f"    ⚠ {message}", "warn")

                    if images is not None and not images and not stop_event.is_set():
                        # 页面没有嵌入图片（例如矢量/文字页）时，渲染整页避免漏页。
                        try:
                            target = output_dir / f"{prefix}_p{page_number:04d}_render.png"
                            render_page_to_png(page, target)
                            pdf_images += 1
                            report["exported_images"] += 1
                            report["rendered_pages"] += 1
                            log(f"    第 {page_number} 页没有嵌入图片，已按页面渲染为 PNG。", "info")
                        except Exception as exc:  # noqa: BLE001
                            pdf_failed += 1
                            report["failed_images"] += 1
                            message = f"{pdf.name} 第 {page_number} 页渲染失败：{short_error(exc)}"
                            report["warnings"].append(message)
                            log(f"    ⚠ {message}", "warn")

                done_pages += 1
                if on_progress:
                    on_progress(done_pages, total_pages, pdf.name, page_number, page_count, job_index, job_total)

            if pdf_completed:
                if pdf_failed:
                    log(f"    导出 {pdf_images} 张图片，{pdf_failed} 张失败。", "warn")
                else:
                    log(f"    导出 {pdf_images} 张图片。", "ok")
                if len(report["failed_pdfs"]) == pdf_errors_before:
                    report["successful_pdfs"] += 1
        except Exception as exc:  # noqa: BLE001
            message = short_error(exc)
            report["failed_pdfs"].append({"file": pdf.name, "error": message})
            log(f"✗ {pdf.name}：{message}", "error")
        finally:
            if doc is not None:
                try:
                    doc.close()
                except Exception:  # noqa: BLE001
                    pass

    finalize()

    elapsed = report["duration_seconds"]
    if report["cancelled"]:
        log(f"已取消：已导出 {report['exported_images']} 张图片，用时 {elapsed:.1f} 秒。", "warn")
    elif report["failed_pdfs"] or report["failed_images"]:
        log(
            "提取结束（有失败项）：成功处理 "
            f"{report['successful_pdfs']}/{report['total_pdfs']} 个 PDF，导出 "
            f"{report['exported_images']} 张图片，{report['failed_images']} 张图片失败，"
            f"用时 {elapsed:.1f} 秒。",
            "warn",
        )
    else:
        log(
            f"✓ 全部完成：{report['successful_pdfs']} 个 PDF，共导出 "
            f"{report['exported_images']} 张图片，用时 {elapsed:.1f} 秒。",
            "ok",
        )
    return report


# ---------------------------------------------------------------------------
# 图形界面
# ---------------------------------------------------------------------------


def _set_dpi_awareness() -> None:
    if os.name != "nt":
        return
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(1)
    except Exception:  # noqa: BLE001
        try:
            ctypes.windll.user32.SetProcessDPIAware()
        except Exception:  # noqa: BLE001
            pass


def _write_error_log(app_dir: Path, context: str, details: str) -> None:
    try:
        path = app_dir / "pdf_extractor_error.log"
        with path.open("a", encoding="utf-8") as fh:
            fh.write(f"\n[{time.strftime('%Y-%m-%d %H:%M:%S')}] {context}\n{details}\n")
    except Exception:  # noqa: BLE001
        pass


def run_gui() -> int:
    import tkinter as tk
    import tkinter.font as tkfont
    from tkinter import messagebox, ttk

    _set_dpi_awareness()
    root = tk.Tk()
    app_dir = get_app_dir()
    output_dir = app_dir / OUTPUT_DIR_NAME

    # ---- 颜色与字体 -------------------------------------------------------
    BG = "#F3F6FB"
    CARD = "#FFFFFF"
    BORDER = "#E1E7F0"
    TEXT = "#162033"
    MUTED = "#64748B"
    ACCENT = "#2563EB"
    ACCENT_HOVER = "#1D4ED8"
    TUTORIAL_BG = "#EDF4FF"
    TUTORIAL_BORDER = "#CFE0FF"
    LOG_BG = "#F8FAFC"
    OK = "#15803D"
    WARN = "#B45309"
    ERROR = "#B91C1C"

    root.title(APP_NAME)
    root.configure(bg=BG)

    available = set(tkfont.families(root))
    family = "Microsoft YaHei UI" if "Microsoft YaHei UI" in available else "Segoe UI"
    f_title = tkfont.Font(root, family=family, size=20, weight="bold")
    f_sub = tkfont.Font(root, family=family, size=10)
    f_section = tkfont.Font(root, family=family, size=11, weight="bold")
    f_body = tkfont.Font(root, family=family, size=10)
    f_hint = tkfont.Font(root, family=family, size=9)
    f_entry = tkfont.Font(root, family=family, size=11)
    f_button = tkfont.Font(root, family=family, size=10, weight="bold")
    f_small_button = tkfont.Font(root, family=family, size=9)
    f_log = tkfont.Font(root, family=family, size=9)

    try:
        scale = max(1.0, root.winfo_fpixels("1i") / 96.0)
    except Exception:  # noqa: BLE001
        scale = 1.0

    def px(value: int) -> int:
        return max(1, int(round(value * scale)))

    # ---- 界面样式 ---------------------------------------------------------
    style = ttk.Style(root)
    try:
        style.theme_use("clam")
    except tk.TclError:
        pass

    style.configure("Base.TFrame", background=BG)
    style.configure("Card.TFrame", background=CARD)
    style.configure("Tutorial.TFrame", background=TUTORIAL_BG)

    style.configure("Title.TLabel", background=BG, foreground=TEXT, font=f_title)
    style.configure("Sub.TLabel", background=BG, foreground=MUTED, font=f_sub)
    style.configure("Badge.TLabel", background="#E7F6EE", foreground=OK, font=f_hint, padding=(10, 4))
    style.configure("Section.TLabel", background=CARD, foreground=TEXT, font=f_section)
    style.configure("Body.TLabel", background=CARD, foreground=TEXT, font=f_body)
    style.configure("Hint.TLabel", background=CARD, foreground=MUTED, font=f_hint)
    style.configure("Footer.TLabel", background=BG, foreground=MUTED, font=f_hint)
    style.configure("TutorialTitle.TLabel", background=TUTORIAL_BG, foreground=ACCENT, font=f_section)
    style.configure("Tutorial.TLabel", background=TUTORIAL_BG, foreground="#274168", font=f_body)
    style.configure("Status.TLabel", background=CARD, foreground=MUTED, font=f_hint)

    style.configure(
        "Primary.TButton",
        background=ACCENT,
        foreground="#FFFFFF",
        font=f_button,
        borderwidth=0,
        focusthickness=0,
        padding=(px(22), px(10)),
        relief="flat",
    )
    style.map(
        "Primary.TButton",
        background=[("disabled", "#A9BDEB"), ("pressed", "#1E40AF"), ("active", ACCENT_HOVER)],
        foreground=[("disabled", "#F8FAFF")],
    )

    style.configure(
        "Secondary.TButton",
        background="#FFFFFF",
        foreground=TEXT,
        font=f_body,
        borderwidth=1,
        bordercolor="#D5DDE9",
        lightcolor="#D5DDE9",
        darkcolor="#D5DDE9",
        focusthickness=0,
        padding=(px(16), px(9)),
        relief="solid",
    )
    style.map(
        "Secondary.TButton",
        background=[("disabled", "#F8FAFC"), ("pressed", "#E9EFF8"), ("active", "#F1F5F9")],
        foreground=[("disabled", "#9AA8BC")],
        bordercolor=[("disabled", "#E5EAF2"), ("active", "#C4CFDE")],
    )

    style.configure(
        "Link.TButton",
        background=CARD,
        foreground=ACCENT,
        font=f_small_button,
        borderwidth=0,
        focusthickness=0,
        padding=(px(6), px(3)),
        relief="flat",
    )
    style.map(
        "Link.TButton",
        background=[("pressed", "#E8F0FE"), ("active", "#F1F6FF")],
        foreground=[("disabled", "#9AA8BC")],
    )

    style.configure(
        "Modern.TEntry",
        fieldbackground="#FFFFFF",
        foreground=TEXT,
        insertcolor=ACCENT,
        bordercolor="#CBD5E1",
        lightcolor="#CBD5E1",
        darkcolor="#CBD5E1",
        padding=(px(10), px(8)),
        relief="flat",
    )
    style.map(
        "Modern.TEntry",
        bordercolor=[("focus", ACCENT)],
        lightcolor=[("focus", ACCENT)],
        darkcolor=[("focus", ACCENT)],
    )

    style.configure(
        "Modern.TCheckbutton",
        background=CARD,
        foreground=MUTED,
        font=f_hint,
        focuscolor=CARD,
    )
    style.map("Modern.TCheckbutton", background=[("active", CARD)])

    style.configure(
        "Accent.Horizontal.TProgressbar",
        background=ACCENT,
        troughcolor="#E7EDF6",
        bordercolor="#E7EDF6",
        lightcolor=ACCENT,
        darkcolor=ACCENT,
        thickness=px(9),
    )

    # ---- 窗口尺寸 ---------------------------------------------------------
    win_w, win_h = px(790), px(700)
    min_w, min_h = px(690), px(630)
    try:
        screen_w, screen_h = root.winfo_screenwidth(), root.winfo_screenheight()
        max_w, max_h = max(620, screen_w - 60), max(560, screen_h - 100)
        win_w, win_h = min(win_w, max_w), min(win_h, max_h)
        min_w, min_h = min(min_w, max_w), min(min_h, max_h)
        pos_x = max(0, (screen_w - win_w) // 2)
        pos_y = max(0, (screen_h - win_h) // 2 - px(20))
    except Exception:  # noqa: BLE001
        pos_x, pos_y = 80, 60
    root.geometry(f"{win_w}x{win_h}+{pos_x}+{pos_y}")
    root.minsize(min_w, min_h)

    icon_path = resource_path("assets/app.ico")
    try:
        if icon_path.exists():
            root.iconbitmap(default=str(icon_path))
    except Exception:  # noqa: BLE001
        pass

    # ---- 界面构建 ---------------------------------------------------------
    outer = ttk.Frame(root, style="Base.TFrame")
    outer.grid(row=0, column=0, sticky="nsew", padx=px(24), pady=px(16))
    root.columnconfigure(0, weight=1)
    root.rowconfigure(0, weight=1)
    outer.columnconfigure(0, weight=1)
    outer.rowconfigure(2, weight=1)

    # 顶部标题
    header = ttk.Frame(outer, style="Base.TFrame")
    header.grid(row=0, column=0, sticky="ew", pady=(0, px(12)))
    header.columnconfigure(0, weight=1)
    title_label = ttk.Label(header, text=APP_NAME, style="Title.TLabel")
    title_label.grid(row=0, column=0, sticky="w")
    badge = ttk.Label(header, text="本地处理 · 文件不上传", style="Badge.TLabel")
    badge.grid(row=0, column=1, sticky="e", padx=(px(12), 0))
    sub = ttk.Label(
        header,
        text=f"把 PDF 里的图片原样导出到 imageoutput 文件夹   ·   v{APP_VERSION}",
        style="Sub.TLabel",
    )
    sub.grid(row=1, column=0, columnspan=2, sticky="w", pady=(px(5), 0))

    # 使用教程卡片
    tutorial_border = tk.Frame(
        outer,
        bg=TUTORIAL_BORDER,
        highlightthickness=0,
        bd=0,
    )
    tutorial_border.grid(row=1, column=0, sticky="ew", pady=(0, px(12)))
    tutorial = ttk.Frame(tutorial_border, style="Tutorial.TFrame")
    tutorial.pack(fill="both", expand=True, padx=1, pady=1)
    tutorial_inner = ttk.Frame(tutorial, style="Tutorial.TFrame")
    tutorial_inner.pack(fill="both", expand=True, padx=px(16), pady=px(12))
    tutorial_inner.columnconfigure(0, weight=1)
    ttk.Label(tutorial_inner, text="使用教程", style="TutorialTitle.TLabel").grid(
        row=0, column=0, sticky="w", pady=(0, px(4))
    )
    tutorial_steps = [
        "① 把本程序和需要处理的 PDF 放在同一个文件夹，程序会自动扫描。",
        "② 在下方输入 PDF 密码；没有密码就留空。",
        "③ 点击「开始提取」，完成后图片保存在本文件夹的 imageoutput 中。",
    ]
    for i, step in enumerate(tutorial_steps, start=1):
        ttk.Label(tutorial_inner, text=step, style="Tutorial.TLabel").grid(
            row=i, column=0, sticky="w", pady=px(2)
        )

    # 主卡片
    main_border = tk.Frame(outer, bg=BORDER, highlightthickness=0, bd=0)
    main_border.grid(row=2, column=0, sticky="nsew")
    main = ttk.Frame(main_border, style="Card.TFrame")
    main.pack(fill="both", expand=True, padx=1, pady=1)
    main_inner = ttk.Frame(main, style="Card.TFrame")
    main_inner.pack(fill="both", expand=True, padx=px(18), pady=px(15))
    main_inner.columnconfigure(0, weight=0)
    main_inner.columnconfigure(1, weight=1)
    # 行：0 文件夹，1 密码标签+输入，2 提示，3 按钮，4 进度条，5 状态，6 日志
    # 让日志区吸收窗口高度变化

    # 文件夹信息行
    folder_row = ttk.Frame(main_inner, style="Card.TFrame")
    folder_row.grid(row=0, column=0, columnspan=2, sticky="ew", pady=(0, px(10)))
    folder_row.columnconfigure(0, weight=1)
    folder_text = f"文件夹：{shorten_path(app_dir, 58)}"
    ttk.Label(folder_row, text=folder_text, style="Hint.TLabel").grid(row=0, column=0, sticky="w")
    pdf_count_var = tk.StringVar(value="")
    pdf_count_label = tk.Label(
        folder_row,
        textvariable=pdf_count_var,
        bg=CARD,
        fg=ACCENT,
        font=f_hint,
        padx=0,
    )
    pdf_count_label.grid(row=0, column=1, sticky="e", padx=(px(10), px(4)))
    rescan_button = ttk.Button(folder_row, text="重新扫描", style="Link.TButton")
    rescan_button.grid(row=0, column=2, sticky="e")

    # 密码行
    password_row = ttk.Frame(main_inner, style="Card.TFrame")
    password_row.grid(row=1, column=0, columnspan=2, sticky="ew")
    password_row.columnconfigure(1, weight=1)
    ttk.Label(password_row, text="PDF 密码", style="Section.TLabel").grid(
        row=0, column=0, sticky="w", padx=(0, px(12)), pady=(0, px(4))
    )
    password_var = tk.StringVar(value="")
    password_entry = ttk.Entry(
        password_row,
        textvariable=password_var,
        style="Modern.TEntry",
        font=f_entry,
        show="●",
    )
    password_entry.grid(row=0, column=1, sticky="ew", pady=(0, px(4)))
    show_password_var = tk.BooleanVar(value=False)

    def toggle_password() -> None:
        password_entry.configure(show="" if show_password_var.get() else "●")

    show_password = ttk.Checkbutton(
        password_row,
        text="显示密码",
        variable=show_password_var,
        command=toggle_password,
        style="Modern.TCheckbutton",
        takefocus=False,
    )
    show_password.grid(row=0, column=2, sticky="e", padx=(px(10), 0), pady=(0, px(4)))

    ttk.Label(
        main_inner,
        text="没有密码就留空；密码只用于打开本文件夹中的 PDF。",
        style="Hint.TLabel",
    ).grid(row=2, column=0, columnspan=2, sticky="w", pady=(0, px(10)))

    # 按钮行
    button_row = ttk.Frame(main_inner, style="Card.TFrame")
    button_row.grid(row=3, column=0, columnspan=2, sticky="ew", pady=(0, px(12)))
    start_button = ttk.Button(button_row, text="开始提取", style="Primary.TButton")
    start_button.grid(row=0, column=0, sticky="w")
    cancel_button = ttk.Button(button_row, text="取消", style="Secondary.TButton", state="disabled")
    cancel_button.grid(row=0, column=1, sticky="w", padx=(px(8), 0))
    open_button = ttk.Button(
        button_row,
        text="打开输出文件夹",
        style="Secondary.TButton",
        state="disabled",
    )
    open_button.grid(row=0, column=2, sticky="e")
    button_row.columnconfigure(1, weight=1)

    # 进度条与状态
    progress_var = tk.DoubleVar(value=0.0)
    progress_bar = ttk.Progressbar(
        main_inner,
        variable=progress_var,
        maximum=100.0,
        style="Accent.Horizontal.TProgressbar",
    )
    progress_bar.grid(row=4, column=0, columnspan=2, sticky="ew", pady=(0, px(6)))
    status_var = tk.StringVar(value="准备就绪。")
    ttk.Label(main_inner, textvariable=status_var, style="Status.TLabel").grid(
        row=5, column=0, columnspan=2, sticky="w", pady=(0, px(8))
    )

    # 日志框
    log_border = tk.Frame(main_inner, bg="#E5EAF2", bd=0, highlightthickness=0)
    log_border.grid(row=6, column=0, columnspan=2, sticky="nsew")
    main_inner.rowconfigure(6, weight=1)
    log_inner = tk.Frame(log_border, bg=LOG_BG)
    log_inner.pack(fill="both", expand=True, padx=1, pady=1)
    log_inner.rowconfigure(0, weight=1)
    log_inner.columnconfigure(0, weight=1)
    log_text = tk.Text(
        log_inner,
        height=7,
        wrap="word",
        bg=LOG_BG,
        fg=TEXT,
        font=f_log,
        relief="flat",
        bd=0,
        padx=px(10),
        pady=px(8),
        insertbackground=TEXT,
        selectbackground="#CFE0FF",
        selectforeground=TEXT,
        state="disabled",
        cursor="arrow",
    )
    log_text.grid(row=0, column=0, sticky="nsew")
    log_scroll = ttk.Scrollbar(log_inner, orient="vertical", command=log_text.yview)
    log_scroll.grid(row=0, column=1, sticky="ns")
    log_text.configure(yscrollcommand=log_scroll.set)
    log_text.tag_configure("info", foreground=TEXT)
    log_text.tag_configure("ok", foreground=OK)
    log_text.tag_configure("warn", foreground=WARN)
    log_text.tag_configure("error", foreground=ERROR)
    log_text.tag_configure("muted", foreground=MUTED)

    footer = ttk.Label(
        outer,
        text="输出命名：<PDF 文件名>_p<页码>_<序号>.<格式>   ·   JPEG 原样保存，其余格式自动转为 PNG",
        style="Footer.TLabel",
    )
    footer.grid(row=3, column=0, sticky="w", pady=(px(8), 0))

    # ---- 状态与逻辑 -------------------------------------------------------
    events: "queue.Queue[tuple]" = queue.Queue()
    state: dict = {
        "running": False,
        "closing": False,
        "pdfs": [],
        "stop_event": threading.Event(),
        "worker": None,
        "last_report": None,
        "output_dir": output_dir,
    }

    def append_log(message: str, level: str = "info") -> None:
        if level not in ("info", "ok", "warn", "error", "muted"):
            level = "info"
        log_text.configure(state="normal")
        log_text.insert(tk.END, message + "\n", level)
        log_text.see(tk.END)
        log_text.configure(state="disabled")

    def clear_log() -> None:
        log_text.configure(state="normal")
        log_text.delete("1.0", tk.END)
        log_text.configure(state="disabled")

    def refresh_output_button() -> None:
        exists = state["output_dir"].is_dir()
        open_button.configure(state="normal" if exists and not state["running"] else "disabled")

    def scan_pdfs(log_list: bool = True, clear: bool = True) -> None:
        pdfs = find_pdfs(app_dir)
        state["pdfs"] = pdfs
        if pdfs:
            pdf_count_var.set(f"已找到 {len(pdfs)} 个 PDF")
            pdf_count_label.configure(fg=ACCENT)
        else:
            pdf_count_var.set("未找到 PDF")
            pdf_count_label.configure(fg=WARN)
        if clear:
            clear_log()
        if log_list:
            append_log(f"扫描文件夹：{app_dir}", "info")
            if pdfs:
                append_log(f"已找到 {len(pdfs)} 个 PDF：", "info")
                for i, pdf in enumerate(pdfs, 1):
                    try:
                        size_mb = pdf.stat().st_size / (1024 * 1024)
                        append_log(f"  {i:02d}. {pdf.name}  （{size_mb:.1f} MB）", "info")
                    except OSError:
                        append_log(f"  {i:02d}. {pdf.name}", "info")
                append_log("请输入密码后点击「开始提取」；没有密码直接留空。", "muted")
            else:
                append_log("请把需要处理的 PDF 和本程序放在同一个文件夹，然后点击「重新扫描」。", "warn")
        if not state["running"]:
            start_button.configure(state="normal" if pdfs else "disabled")
        refresh_output_button()

    def start_extraction() -> None:
        if state["running"]:
            return
        pdfs = find_pdfs(app_dir)
        state["pdfs"] = pdfs
        if pdfs:
            pdf_count_var.set(f"已找到 {len(pdfs)} 个 PDF")
            pdf_count_label.configure(fg=ACCENT)
        else:
            pdf_count_var.set("未找到 PDF")
            pdf_count_label.configure(fg=WARN)
        if not pdfs:
            messagebox.showwarning(
                APP_NAME,
                "没有找到 PDF 文件。\n\n请把 PDF 和本程序放在同一个文件夹，再点击「重新扫描」。",
                parent=root,
            )
            return

        outdir: Path = state["output_dir"]
        try:
            if outdir.exists() and not outdir.is_dir():
                raise OSError("imageoutput 已存在，但不是文件夹")
            outdir.mkdir(parents=True, exist_ok=True)
        except OSError as exc:
            messagebox.showerror(
                APP_NAME,
                f"无法创建输出文件夹 imageoutput：\n{short_error(exc)}",
                parent=root,
            )
            return

        password = password_var.get()
        state["running"] = True
        state["stop_event"] = threading.Event()
        state["last_report"] = None
        progress_var.set(0.0)
        status_var.set("正在检查密码与页数…")
        start_button.configure(state="disabled")
        cancel_button.configure(state="normal")
        open_button.configure(state="disabled")
        password_entry.configure(state="disabled")
        show_password.configure(state="disabled")
        rescan_button.configure(state="disabled")

        clear_log()
        append_log(f"▶ 开始提取，共 {len(pdfs)} 个 PDF…", "info")
        state["pdfs"] = pdfs

        stop_event = state["stop_event"]

        def emit_log(message: str, level: str = "info") -> None:
            events.put(("log", message, level))

        def emit_progress(*args) -> None:
            events.put(("progress", args))

        def emit_phase(text: str) -> None:
            events.put(("phase", text))

        def worker() -> None:
            try:
                report = extract_all(
                    pdfs=pdfs,
                    password=password,
                    output_dir=outdir,
                    stop_event=stop_event,
                    on_log=emit_log,
                    on_progress=emit_progress,
                    on_phase=emit_phase,
                )
            except Exception as exc:  # noqa: BLE001
                details = traceback.format_exc()
                _write_error_log(app_dir, "提取线程异常", details)
                events.put(("fatal", short_error(exc)))
            else:
                events.put(("done", report))

        thread = threading.Thread(target=worker, name="pdf-extract-worker", daemon=True)
        state["worker"] = thread
        thread.start()

    def cancel_extraction() -> None:
        if not state["running"]:
            return
        state["stop_event"].set()
        cancel_button.configure(state="disabled")
        status_var.set("正在取消，请稍候…")
        append_log("正在取消，请稍候…", "warn")

    def open_output_folder() -> None:
        outdir: Path = state["output_dir"]
        if not outdir.is_dir():
            messagebox.showinfo(APP_NAME, "还没有输出文件夹，请先运行一次提取。", parent=root)
            return
        try:
            os.startfile(str(outdir))  # type: ignore[attr-defined]
        except Exception as exc:  # noqa: BLE001
            messagebox.showerror(APP_NAME, f"无法打开输出文件夹：\n{short_error(exc)}", parent=root)

    def finish_running_state() -> None:
        state["running"] = False
        state["stop_event"].clear()
        start_button.configure(state="normal" if state["pdfs"] else "disabled")
        cancel_button.configure(state="disabled")
        password_entry.configure(state="normal")
        show_password.configure(state="normal")
        rescan_button.configure(state="normal")
        refresh_output_button()

    def handle_done(report: dict) -> None:
        finish_running_state()
        state["last_report"] = report
        cancelled = bool(report.get("cancelled"))
        exported = int(report.get("exported_images") or 0)
        failed_pdfs = list(report.get("failed_pdfs") or [])
        failed_images = int(report.get("failed_images") or 0)
        warnings = list(report.get("warnings") or [])
        successful = int(report.get("successful_pdfs") or 0)
        total = int(report.get("total_pdfs") or 0)

        if cancelled:
            status_var.set(f"已取消：已导出 {exported} 张图片。")
            messagebox.showinfo(
                APP_NAME,
                f"已取消提取。\n\n已导出图片：{exported} 张\n输出文件夹：{OUTPUT_DIR_NAME}",
                parent=root,
            )
            return

        if not report.get("output_dir") or (not successful and failed_pdfs):
            status_var.set("提取未完成，请查看运行记录。")
            if not failed_pdfs:
                # 没有 PDF 或无法创建输出目录
                reason = warnings[0] if warnings else "没有可处理的 PDF。"
                messagebox.showwarning(APP_NAME, reason, parent=root)
            else:
                lines = [f"{item['file'] or '输出文件夹'}：{item['error']}" for item in failed_pdfs[:5]]
                if len(failed_pdfs) > 5:
                    lines.append(f"……另有 {len(failed_pdfs) - 5} 个失败项")
                messagebox.showwarning(
                    APP_NAME,
                    "没有成功提取任何 PDF。\n\n" + "\n".join(lines),
                    parent=root,
                )
            return

        if failed_pdfs or failed_images:
            progress_var.set(100.0)
            status_var.set(
                f"提取结束（有失败项）：导出 {exported} 张，失败 PDF {len(failed_pdfs)} 个，失败图片 {failed_images} 张。"
            )
            summary = (
                "提取结束，但有失败项。\n\n"
                f"成功处理 PDF：{successful}/{total} 个\n"
                f"导出图片：{exported} 张\n"
                f"失败图片：{failed_images} 张\n"
                f"打开失败的 PDF：{len(failed_pdfs)} 个\n\n"
                "详细原因已写入「运行记录」。"
            )
            if messagebox.askyesno(
                APP_NAME,
                summary + f"\n\n是否打开输出文件夹 {OUTPUT_DIR_NAME}？",
                parent=root,
            ):
                open_output_folder()
            return

        progress_var.set(100.0)
        status_var.set(f"完成：{successful} 个 PDF，共导出 {exported} 张图片。")
        summary = (
            "提取完成！\n\n"
            f"PDF：{successful}/{total} 个\n"
            f"导出图片：{exported} 张\n"
            f"输出文件夹：{OUTPUT_DIR_NAME}\n"
        )
        if messagebox.askyesno(
            APP_NAME,
            summary + "\n现在打开输出文件夹吗？",
            parent=root,
        ):
            open_output_folder()

    def poll_events() -> None:
        if state["closing"]:
            return
        try:
            while True:
                event = events.get_nowait()
                kind = event[0]
                if kind == "log":
                    append_log(event[1], event[2])
                elif kind == "phase":
                    status_var.set(event[1])
                elif kind == "progress":
                    done, total, pdf_name, page_no, page_count, job_idx, job_total = event[1]
                    fraction = (done / total * 100.0) if total else 0.0
                    progress_var.set(max(0.0, min(100.0, fraction)))
                    status_var.set(
                        f"正在提取：{pdf_name}  ·  第 {page_no}/{page_count} 页  ·  总进度 {done}/{total} 页"
                    )
                elif kind == "fatal":
                    finish_running_state()
                    append_log(f"✗ 程序发生异常：{event[1]}", "error")
                    append_log("详细信息已写入 pdf_extractor_error.log。", "muted")
                    status_var.set("提取出错，请查看运行记录。")
                    messagebox.showerror(
                        APP_NAME,
                        f"提取过程中发生异常：\n{event[1]}\n\n详细信息已写入程序目录的 pdf_extractor_error.log。",
                        parent=root,
                    )
                elif kind == "done":
                    handle_done(event[1])
        except queue.Empty:
            pass
        except Exception:  # noqa: BLE001
            details = traceback.format_exc()
            _write_error_log(app_dir, "界面事件处理异常", details)
            try:
                messagebox.showerror(APP_NAME, "界面处理发生异常，详细信息已写入错误日志。", parent=root)
            except Exception:  # noqa: BLE001
                pass
        if not state["closing"]:
            root.after(70, poll_events)

    def on_close() -> None:
        if state["running"]:
            if not messagebox.askyesno(
                APP_NAME,
                "正在提取图片，确定要停止并退出吗？",
                parent=root,
            ):
                return
            state["stop_event"].set()
        state["closing"] = True
        try:
            root.destroy()
        except Exception:  # noqa: BLE001
            pass

    # ---- 事件绑定与启动 ---------------------------------------------------
    start_button.configure(command=start_extraction)
    cancel_button.configure(command=cancel_extraction)
    open_button.configure(command=open_output_folder)
    rescan_button.configure(command=lambda: scan_pdfs(log_list=True, clear=True))
    password_entry.bind("<Return>", lambda _event: start_extraction())
    root.protocol("WM_DELETE_WINDOW", on_close)

    def report_callback_exception(exc_type, exc_value, exc_tb) -> None:  # noqa: ANN001
        details = "".join(traceback.format_exception(exc_type, exc_value, exc_tb))
        _write_error_log(app_dir, "Tk 回调异常", details)
        try:
            messagebox.showerror(
                APP_NAME,
                f"程序遇到未预期的问题：\n{short_error(exc_value)}\n\n详细信息已写入 pdf_extractor_error.log。",
                parent=root,
            )
        except Exception:  # noqa: BLE001
            pass

    root.report_callback_exception = report_callback_exception

    scan_pdfs(log_list=True, clear=True)
    refresh_output_button()
    password_entry.focus_set()
    root.after(70, poll_events)
    root.mainloop()
    return 0


# ---------------------------------------------------------------------------
# 命令行模式（供自动化测试 / 批处理使用）
# ---------------------------------------------------------------------------


def run_cli(password: str, report_path: Optional[str]) -> int:
    app_dir = get_app_dir()
    pdfs = find_pdfs(app_dir)
    outdir = app_dir / OUTPUT_DIR_NAME

    def log(message: str, level: str = "info") -> None:
        prefix = {"ok": "[OK] ", "warn": "[WARN] ", "error": "[ERROR] "}.get(level, "")
        if sys.stdout is not None:
            try:
                print(prefix + message, flush=True)
            except Exception:  # noqa: BLE001
                pass

    logs: list[str] = []

    def collect_log(message: str, level: str = "info") -> None:
        logs.append(f"[{level}] {message}")
        log(message, level)

    report: dict
    if not pdfs:
        report = {
            "ok": False,
            "cancelled": False,
            "total_pdfs": 0,
            "successful_pdfs": 0,
            "failed_pdfs": [],
            "exported_images": 0,
            "rendered_pages": 0,
            "failed_images": 0,
            "warnings": ["程序所在文件夹中没有找到 PDF 文件"],
            "output_dir": str(outdir),
            "duration_seconds": 0.0,
            "failed_pdf_count": 0,
        }
        collect_log("没有找到 PDF 文件。", "error")
    else:
        try:
            report = extract_all(
                pdfs=pdfs,
                password=password,
                output_dir=outdir,
                on_log=collect_log,
            )
        except Exception as exc:  # noqa: BLE001
            details = traceback.format_exc()
            _write_error_log(app_dir, "命令行提取异常", details)
            report = {
                "ok": False,
                "cancelled": False,
                "total_pdfs": len(pdfs),
                "successful_pdfs": 0,
                "failed_pdfs": [{"file": "", "error": short_error(exc)}],
                "exported_images": 0,
                "rendered_pages": 0,
                "failed_images": 0,
                "warnings": [],
                "output_dir": str(outdir),
                "duration_seconds": 0.0,
                "failed_pdf_count": 1,
            }
            collect_log(f"提取异常：{short_error(exc)}", "error")

    report["log_lines"] = logs
    report["app_version"] = APP_VERSION
    report["folder"] = str(app_dir)

    if report_path:
        try:
            path = Path(report_path)
            if not path.is_absolute():
                path = Path.cwd() / path
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        except Exception as exc:  # noqa: BLE001
            log(f"无法写入报告文件：{short_error(exc)}", "error")
            return 1

    return 0 if report.get("ok") else 1


def main() -> int:
    if sys.stdout is not None and sys.stderr is not None:
        parser = argparse.ArgumentParser(
            prog=APP_NAME,
            description="扫描程序所在文件夹里的 PDF，并把图片导出到 imageoutput。",
        )
    else:
        parser = argparse.ArgumentParser(prog=APP_NAME, add_help=False)

    parser.add_argument("--cli", action="store_true", help="命令行模式，不打开图形界面")
    parser.add_argument("--password", default="", help="PDF 密码（没有密码则留空）")
    parser.add_argument("--report", default="", help="命令行模式把 JSON 报告写入指定路径")

    if sys.stdout is not None and sys.stderr is not None:
        args = parser.parse_args()
    else:
        args, _unknown = parser.parse_known_args()

    if args.cli:
        return run_cli(args.password, args.report or None)

    try:
        return run_gui()
    except Exception as exc:  # noqa: BLE001
        app_dir = get_app_dir()
        details = traceback.format_exc()
        _write_error_log(app_dir, "程序启动异常", details)
        if sys.stdout is not None:
            try:
                print(f"启动失败：{short_error(exc)}", file=sys.stderr)
            except Exception:  # noqa: BLE001
                pass
        try:
            import tkinter as tk
            from tkinter import messagebox

            root = tk.Tk()
            root.withdraw()
            messagebox.showerror(
                APP_NAME,
                f"程序启动失败：\n{short_error(exc)}\n\n"
                "详细信息已写入程序目录的 pdf_extractor_error.log。",
                parent=root,
            )
            root.destroy()
        except Exception:  # noqa: BLE001
            pass
        return 1


if __name__ == "__main__":
    sys.exit(main())
