import sys, math
from PIL import Image, ImageDraw, ImageFont
src = Image.open('/tmp/img/dog.jpg').convert('RGB')
truck = src.crop((462, 68, 692, 174))  # white pickup
def police(t):
    t = t.copy()
    d = ImageDraw.Draw(t)
    try:
        f = ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf', 26)
    except Exception:
        f = ImageFont.load_default()
    d.text((52, 56), "POLICE", fill=(10, 30, 120), font=f)
    return t
pol = police(truck)
pol.save('police_truck.png'); truck.save('plain_truck.png')
W, H = 2048, 1024
frames = int(sys.argv[1]) if len(sys.argv) > 1 else 60
for i in range(frames):
    img = Image.new('RGB', (W, H))
    d = ImageDraw.Draw(img)
    for y in range(H // 2):
        c = int(140 + 80 * y / (H / 2)); d.line([(0, y), (W, y)], fill=(c - 40, c - 20, c))
    d.rectangle([0, H // 2, W, H], fill=(70, 70, 72))
    for k in range(0, W, 128):
        d.rectangle([k, H // 2 + 60, k + 60, H // 2 + 66], fill=(220, 220, 220))
    t = i / frames
    bearing = 60 + 50 * t
    scale = 1.25 + 0.3 * math.sin(math.pi * t)
    p = pol.resize((int(pol.width * scale), int(pol.height * scale)), Image.LANCZOS)
    cx = int((bearing / 360 + 0.5) * W) % W
    img.paste(p, (cx - p.width // 2, H // 2 + 40 - p.height))
    q = truck.resize((int(truck.width * 1.25), int(truck.height * 1.25)), Image.LANCZOS)
    cx2 = int(((290 - 360) / 360 + 0.5) * W)
    img.paste(q, (cx2 - q.width // 2, H // 2 + 40 - q.height))
    img.save(f'f{i:03d}.png')
