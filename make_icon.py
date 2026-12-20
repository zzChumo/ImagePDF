from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter

S = 1024
OUT = Path(__file__).resolve().parent / "assets"
OUT.mkdir(exist_ok=True)

# Vertical blue-violet gradient background with rounded corners.
grad = Image.new("RGB", (S, S))
top = (37, 99, 235)
bottom = (79, 70, 229)
for y in range(S):
    t = y / (S - 1)
    color = tuple(round(top[i] * (1 - t) + bottom[i] * t) for i in range(3))
    ImageDraw.Draw(grad).line([(0, y), (S, y)], fill=color)

mask = Image.new("L", (S, S), 0)
ImageDraw.Draw(mask).rounded_rectangle((36, 36, S - 36, S - 36), radius=228, fill=255)

base = Image.new("RGBA", (S, S), (0, 0, 0, 0))
shadow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
sd = ImageDraw.Draw(shadow)
sd.rounded_rectangle((248, 176, 800, 884), radius=58, fill=(7, 22, 74, 120))
shadow = shadow.filter(ImageFilter.GaussianBlur(34))
base.alpha_composite(shadow)
base.paste(grad, (0, 0), mask)

d = ImageDraw.Draw(base)

# White document sheet.
sheet = (250, 144, 774, 846)
d.rounded_rectangle((sheet[0] + 8, sheet[1] + 12, sheet[2] + 8, sheet[3] + 12), radius=58, fill=(8, 22, 68, 70))
d.rounded_rectangle(sheet, radius=58, fill=(255, 255, 255, 255))

# Folded top-right corner of the sheet.
fold_color = (214, 229, 255, 255)
d.polygon([(612, 144), (774, 306), (774, 196), (716, 144)], fill=fold_color)
d.line([(612, 144), (612, 306), (774, 306)], fill=(188, 211, 255, 255), width=14, joint="curve")

# Photo area on the sheet.
photo = (326, 364, 698, 680)
d.rounded_rectangle(photo, radius=42, fill=(219, 234, 254, 255))

# Sun.
d.ellipse((562, 414, 644, 496), fill=(251, 191, 36, 255))

# Mountains clipped inside a rounded photo rectangle.
mountains = Image.new("RGBA", (S, S), (0, 0, 0, 0))
md = ImageDraw.Draw(mountains)
md.polygon([(300, 724), (452, 508), (580, 682), (636, 606), (738, 724)], fill=(37, 99, 235, 255))
md.polygon([(438, 724), (540, 584), (650, 724)], fill=(79, 70, 229, 255))
mmask = Image.new("L", (S, S), 0)
ImageDraw.Draw(mmask).rounded_rectangle(photo, radius=42, fill=255)
base.alpha_composite(Image.composite(mountains, Image.new("RGBA", (S, S), (0, 0, 0, 0)), mmask))

# Down-arrow badge: export/extract.
badge = (566, 580, 842, 856)
d.ellipse((badge[0] + 10, badge[1] + 18, badge[2] + 10, badge[3] + 18), fill=(5, 18, 66, 80))
d.ellipse(badge, fill=(255, 255, 255, 255))
d.ellipse((badge[0] + 15, badge[1] + 15, badge[2] - 15, badge[3] - 15), fill=(37, 99, 235, 255))

cx = (badge[0] + badge[2]) // 2
d.rounded_rectangle((cx - 19, 620, cx + 19, 744), radius=16, fill=(255, 255, 255, 255))
d.polygon([(cx - 62, 720), (cx + 62, 720), (cx, 806)], fill=(255, 255, 255, 255))

# Save multi-resolution ICO.
out_icon = OUT / "app.ico"
base.save(out_icon, format="ICO", sizes=[(16, 16), (20, 20), (24, 24), (32, 32), (40, 40), (48, 48), (64, 64), (128, 128), (256, 256)])
base.resize((256, 256), Image.Resampling.LANCZOS).save(OUT / "app_icon_preview.png")
print("icon:", out_icon, out_icon.stat().st_size)
