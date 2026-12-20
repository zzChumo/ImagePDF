from __future__ import annotations

import sys
import tempfile
import threading
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import pymupdf
from PIL import Image, ImageDraw

import pdf_image_extractor as extractor


def make_source_images(folder: Path) -> tuple[Path, Path]:
    """Create a transparent PNG and an opaque JPEG for synthetic PDFs."""
    folder.mkdir(parents=True, exist_ok=True)

    rgba = Image.new("RGBA", (240, 160), (0, 0, 0, 0))
    draw = ImageDraw.Draw(rgba)
    draw.rectangle((0, 0, 239, 159), fill=(230, 90, 30, 255))
    draw.ellipse((50, 30, 150, 130), fill=(0, 0, 0, 0))
    draw.rectangle((160, 30, 225, 70), fill=(20, 70, 200, 128))
    alpha_png = folder / "alpha.png"
    rgba.save(alpha_png)

    rgb = Image.new("RGB", (200, 120), (30, 140, 90))
    draw = ImageDraw.Draw(rgb)
    draw.rectangle((15, 15, 185, 105), outline=(255, 220, 0), width=5)
    opaque_jpg = folder / "opaque.jpg"
    rgb.save(opaque_jpg, quality=92)
    return alpha_png, opaque_jpg


def make_mixed_pdf(path: Path, alpha_png: Path, opaque_jpg: Path, password: str = "") -> None:
    """Two pages: an image page with alpha/JPEG and a vector-only page."""
    doc = pymupdf.open()
    page = doc.new_page(width=500, height=700)
    page.insert_text((36, 40), "Synthetic image page", fontsize=14)
    page.insert_image(pymupdf.Rect(40, 70, 280, 230), filename=str(alpha_png))
    page.insert_image(pymupdf.Rect(40, 270, 240, 390), filename=str(opaque_jpg))

    vector = doc.new_page(width=300, height=200)
    vector.insert_text((25, 40), "Vector-only page", fontsize=12)
    shape = vector.new_shape()
    shape.draw_rect(pymupdf.Rect(25, 70, 275, 170))
    shape.finish(color=(0, 0, 0), fill=(0.9, 0.9, 1.0))
    shape.commit()

    save_kwargs = {}
    if password:
        save_kwargs = {
            "encryption": pymupdf.PDF_ENCRYPT_AES_256,
            "owner_pw": "owner-secret",
            "user_pw": password,
            "permissions": (
                pymupdf.PDF_PERM_ACCESSIBILITY
                | pymupdf.PDF_PERM_PRINT
                | pymupdf.PDF_PERM_COPY
            ),
        }
    doc.save(path, **save_kwargs)
    doc.close()


def make_two_image_pdf(path: Path, opaque_jpg: Path) -> None:
    doc = pymupdf.open()
    for _ in range(2):
        page = doc.new_page(width=300, height=200)
        page.insert_image(pymupdf.Rect(20, 20, 220, 140), filename=str(opaque_jpg))
    doc.save(path)
    doc.close()


class ExtractorTests(unittest.TestCase):
    def test_extracts_images_and_renders_vector_page(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            alpha_png, opaque_jpg = make_source_images(root / "assets")
            pdf = root / "sample.pdf"
            make_mixed_pdf(pdf, alpha_png, opaque_jpg)
            out = root / "imageoutput"

            report = extractor.extract_all([pdf], "", out)

            self.assertTrue(report["ok"], report)
            self.assertFalse(report["cancelled"])
            self.assertEqual(report["total_pdfs"], 1)
            self.assertEqual(report["successful_pdfs"], 1)
            self.assertEqual(report["exported_images"], 3)
            self.assertEqual(report["rendered_pages"], 1)
            self.assertEqual(report["failed_images"], 0)
            self.assertEqual(report["failed_pdfs"], [])

            files = sorted(out.iterdir())
            self.assertEqual(len(files), 3)
            self.assertFalse(any(".tmp" in item.name for item in files))

            page_images_png = list(out.glob("sample_p0001_*.png"))
            page_images_jpg = list(out.glob("sample_p0001_*.jpg"))
            rendered = out / "sample_p0002_render.png"
            self.assertEqual(len(page_images_png), 1)
            self.assertEqual(len(page_images_jpg), 1)
            self.assertTrue(rendered.is_file())

            with Image.open(page_images_png[0]) as image:
                self.assertEqual(image.mode, "RGBA")
                alpha_range = image.getextrema()[3]
                self.assertEqual(alpha_range, (0, 255))
            with Image.open(page_images_jpg[0]) as image:
                image.verify()
            with Image.open(rendered) as image:
                self.assertEqual(image.format, "PNG")
                self.assertGreaterEqual(image.width, 500)

    def test_password_required_for_encrypted_pdf(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            alpha_png, opaque_jpg = make_source_images(root / "assets")
            pdf = root / "encrypted.pdf"
            password = "correct-horse-battery"
            make_mixed_pdf(pdf, alpha_png, opaque_jpg, password=password)
            out = root / "imageoutput"

            wrong = extractor.extract_all([pdf], "wrong-password", out)
            self.assertFalse(wrong["ok"])
            self.assertEqual(wrong["successful_pdfs"], 0)
            self.assertEqual(wrong["exported_images"], 0)
            self.assertEqual(len(wrong["failed_pdfs"]), 1)
            self.assertEqual(wrong["failed_pdfs"][0]["error"], "密码不正确")

            blank = extractor.extract_all([pdf], "", out)
            self.assertFalse(blank["ok"])
            self.assertEqual(blank["failed_pdfs"][0]["error"], "密码不正确")

            ok = extractor.extract_all([pdf], password, out)
            self.assertTrue(ok["ok"], ok)
            self.assertEqual(ok["successful_pdfs"], 1)
            self.assertEqual(ok["exported_images"], 3)
            self.assertEqual(len(list(out.iterdir())), 3)

    def test_cancel_stops_between_pages(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _, opaque_jpg = make_source_images(root / "assets")
            pdf = root / "two-pages.pdf"
            make_two_image_pdf(pdf, opaque_jpg)
            out = root / "imageoutput"

            stop_event = threading.Event()

            def on_progress(done, total, *rest) -> None:  # noqa: ANN001
                if done >= 1:
                    stop_event.set()

            report = extractor.extract_all(
                [pdf], "", out, stop_event=stop_event, on_progress=on_progress
            )

            self.assertTrue(report["cancelled"])
            self.assertFalse(report["ok"])
            self.assertEqual(report["exported_images"], 1)
            self.assertEqual(report["successful_pdfs"], 0)
            self.assertEqual(len(list(out.iterdir())), 1)

    def test_no_pdfs(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report = extractor.extract_all([], "", Path(tmp) / "imageoutput")
            self.assertFalse(report["ok"])
            self.assertEqual(report["exported_images"], 0)
            self.assertTrue(report["warnings"])

    def test_safe_stem(self) -> None:
        self.assertEqual(extractor.safe_stem("CON"), "CON_")
        self.assertEqual(extractor.safe_stem("..."), "document")
        self.assertEqual(extractor.safe_stem("name. "), "name")
        self.assertEqual(extractor.safe_stem("a/b:c*d?"), "a_b_c_d_")
        self.assertEqual(extractor.safe_stem("示例文档"), "示例文档")


if __name__ == "__main__":
    unittest.main()
