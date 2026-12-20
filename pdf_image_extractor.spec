# -*- mode: python ; coding: utf-8 -*-

from pathlib import Path

project_dir = Path(SPECPATH).resolve()

a = Analysis(
    [str(project_dir / "pdf_image_extractor.py")],
    pathex=[str(project_dir)],
    binaries=[],
    datas=[(str(project_dir / "assets" / "app.ico"), "assets")],
    hiddenimports=[],
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=[
        "onnxruntime",
        "numpy",
        "pandas",
        "PIL",
        "pypdf",
        "pymupdf4llm",
        "pymupdf_layout",
        "matplotlib",
        "scipy",
        "sympy",
        "cv2",
        "IPython",
        "notebook",
        "pytest",
        "tkinter.test",
        "test",
    ],
    noarchive=False,
    optimize=1,
)
pyz = PYZ(a.pure)

exe = EXE(
    pyz,
    a.scripts,
    a.binaries,
    a.datas,
    [],
    name="PDF图片提取器",
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,
    upx_exclude=[],
    runtime_tmpdir=None,
    console=False,
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
    icon=str(project_dir / "assets" / "app.ico"),
    version=str(project_dir / "version_info.txt"),
)
