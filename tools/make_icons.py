import sys
from PIL import Image, ImageDraw, ImageFont
src, res, preview = sys.argv[1], sys.argv[2], sys.argv[3]
import os
img = Image.open(src).convert("RGBA")
w, h = img.size
# Flood-fill the white background from the borders, marking it with a key colour.
rgb = img.convert("RGB")
KEY = (255, 0, 255)
for x, y in [(0,0),(w-1,0),(0,h-1),(w-1,h-1),(w//2,0),(w//2,h-1),(0,h//2),(w-1,h//2)]:
    if rgb.getpixel((x,y))[0] > 230:
        ImageDraw.floodfill(rgb, (x,y), KEY, thresh=60)
px_rgb = rgb.load(); px = img.load()
for y in range(h):
    for x in range(w):
        if px_rgb[x,y] == KEY:
            px[x,y] = (255,255,255,0)
img = img.crop(img.getbbox())
# square canvas
s = max(img.size)
sq = Image.new("RGBA", (s,s), (0,0,0,0))
sq.paste(img, ((s-img.width)//2, (s-img.height)//2), img)

def save(im, rel):
    p = os.path.join(res, rel); os.makedirs(os.path.dirname(p), exist_ok=True); im.save(p, optimize=True)

# 1. overlay logo (transparent)
save(sq.resize((256,256), Image.LANCZOS), "drawable-nodpi/nero_logo.png")

# 2. app icon: drawing on a white rounded square
for folder, size in [("mipmap-mdpi",48),("mipmap-hdpi",72),("mipmap-xhdpi",96),("mipmap-xxhdpi",144),("mipmap-xxxhdpi",192)]:
    big = 4*size
    icon = Image.new("RGBA", (big,big), (0,0,0,0))
    ImageDraw.Draw(icon).rounded_rectangle([0,0,big-1,big-1], radius=big//5, fill=(255,255,255,255))
    pad = big//10
    d = sq.resize((big-2*pad, big-2*pad), Image.LANCZOS)
    icon.paste(d, (pad,pad), d)
    save(icon.resize((size,size), Image.LANCZOS), f"{folder}/ic_launcher.png")

# 3. TV banner 320x180dp -> 640x360 @ xhdpi
B = Image.new("RGBA", (640,360), (24,20,18,255))
d = sq.resize((300,300), Image.LANCZOS)
B.paste(d, (30,30), d)
draw = ImageDraw.Draw(B)
size = 100
while True:
    font = ImageFont.truetype("/System/Library/Fonts/Supplemental/Arial Rounded Bold.ttf", size)
    tb = draw.textbbox((0,0), "NeroTV", font=font)
    if tb[2]-tb[0] <= 270: break
    size -= 2
tx = 330 + (640-330-20 - (tb[2]-tb[0]))//2 - tb[0]
ty = (360 - (tb[3]-tb[1]))//2 - tb[1]
draw.text((tx,ty), "NeroTV", font=font, fill=(255,255,255,255))
save(B, "drawable-xhdpi/banner.png")
B.save(preview)
