# Converts equirect frames f%03d.png into side-by-side dual fisheye (front lens on the left),
# matching Alert360's DualFisheye.sideBySide model (equidistant, 200° FOV, back lens yawed 180°).
import sys, glob, numpy as np
from PIL import Image
S = int(sys.argv[1]) if len(sys.argv) > 1 else 640  # per-lens size
fov = np.radians(200)
yy, xx = np.mgrid[0:S, 0:S].astype(np.float64)
c = S / 2.0; R = S / 2.0
dx = (xx + 0.5 - c); dy = (yy + 0.5 - c)
r = np.hypot(dx, dy); theta = r / R * (fov / 2); phi = np.arctan2(dy, dx)
lx = np.sin(theta) * np.cos(phi); ly = np.sin(theta) * np.sin(phi); lz = np.cos(theta)
valid = r <= R
def sample(eq, x, y, z):
    H, W = eq.shape[:2]
    lon = np.arctan2(x, z); lat = np.arcsin(np.clip(-y, -1, 1))
    u = ((lon / (2 * np.pi) + 0.5) * W).astype(int) % W
    v = np.clip(((0.5 - lat / np.pi) * H).astype(int), 0, H - 1)
    return eq[v, u]
for f in sorted(glob.glob('f*.png')):
    eq = np.asarray(Image.open(f).convert('RGB'))
    front = sample(eq, lx, ly, lz); front[~valid] = 0
    back = sample(eq, -lx, ly, -lz); back[~valid] = 0   # yaw 180: x->-x, z->-z
    Image.fromarray(np.concatenate([front, back], axis=1).astype(np.uint8)).save('d' + f[1:])
