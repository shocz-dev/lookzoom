"""Draw the LookZoom launcher icon and write the Android mipmap PNGs."""
import math
import os
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")
def find_font():
    """Find a bold sans-serif font on this machine."""
    candidates = []
    try:
        import matplotlib
        candidates.append(os.path.join(os.path.dirname(matplotlib.__file__),
                                       "mpl-data", "fonts", "ttf", "DejaVuSans-Bold.ttf"))
    except Exception:
        pass
    for folder in ("/usr/share/fonts", "/usr/local/share/fonts"):
        for dirpath, _, files in os.walk(folder):
            for f in files:
                if f in ("DejaVuSans-Bold.ttf", "LiberationSans-Bold.ttf", "NotoSans-Bold.ttf"):
                    candidates.append(os.path.join(dirpath, f))
    for c in candidates:
        if os.path.exists(c):
            return c
    raise SystemExit("No bold font found. Install matplotlib or a DejaVu font.")


FONT = find_font()

SS = 2                # supersample of the 1024 design
U = 1024 * SS         # work size
K = U / 1024.0        # design unit -> work pixels


def px(v):
    return int(round(v * K))


def layer():
    return Image.new("RGBA", (U, U), (0, 0, 0, 0))


def blur(img, r):
    return img.filter(ImageFilter.GaussianBlur(radius=r * K))


def vgrad(size, top, bottom):
    w, h = size
    g = Image.new("RGBA", size)
    d = ImageDraw.Draw(g)
    for y in range(h):
        t = y / max(1, h - 1)
        c = tuple(int(top[i] + (bottom[i] - top[i]) * t) for i in range(3)) + (255,)
        d.line([(0, y), (w, y)], fill=c)
    return g


def radial(size, cx, cy, r, inner, outer):
    g = Image.new("RGBA", size, outer + (255,))
    d = ImageDraw.Draw(g)
    steps = 60
    for i in range(steps, 0, -1):
        t = i / steps
        rr = r * t
        c = tuple(int(outer[j] + (inner[j] - outer[j]) * (1 - t)) for j in range(3)) + (255,)
        d.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], fill=c)
    return g


def circle_mask(r):
    m = Image.new("L", (U, U), 0)
    d = ImageDraw.Draw(m)
    cx = cy = U // 2
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=255)
    return m


def main():
    # ---------- tile ----------
    x0, y0, x1, y1, rad = px(78), px(82), px(946), px(958), px(178)
    tile_mask = Image.new("L", (U, U), 0)
    ImageDraw.Draw(tile_mask).rounded_rectangle([x0, y0, x1, y1], radius=rad, fill=255)

    tile = vgrad((U, U), (30, 62, 104), (11, 25, 48))
    # soft top-left light
    light = radial((U, U), px(320), px(230), px(620), (90, 145, 205), (30, 62, 104))
    tile = Image.composite(light, tile, blur(circle_mask(px(520)).point(lambda v: int(v * 0.45)), 60))
    tile.putalpha(tile_mask)

    canvas = layer()
    canvas.alpha_composite(tile)

    # bevel: light edge top-left, dark edge bottom-right, clipped to tile
    hi = layer()
    ImageDraw.Draw(hi).rounded_rectangle([x0 + px(5), y0 + px(5), x1 - px(9), y1 - px(9)],
                                         radius=rad, outline=(150, 190, 235, 150), width=px(9))
    hi = blur(hi, 3)
    hi.putalpha(Image.composite(hi.getchannel("A"), Image.new("L", (U, U), 0), tile_mask))
    canvas.alpha_composite(hi)

    lo = layer()
    ImageDraw.Draw(lo).rounded_rectangle([x0 + px(12), y0 + px(12), x1, y1],
                                         radius=rad, outline=(3, 10, 22, 170), width=px(14))
    lo = blur(lo, 4)
    lo.putalpha(Image.composite(lo.getchannel("A"), Image.new("L", (U, U), 0), tile_mask))
    canvas.alpha_composite(lo)

    # ---------- lens ----------
    cx, cy = px(512), px(462)
    lens = layer()
    d = ImageDraw.Draw(lens)

    # drop shadow
    sh = layer()
    ImageDraw.Draw(sh).ellipse([cx - px(292), cy - px(272), cx + px(292), cy + px(312)],
                               fill=(0, 0, 0, 150))
    canvas.alpha_composite(blur(sh, 22))

    def ring(r_out, width, top, bottom, glow=0):
        """Ring filled with a vertical gradient, with an optional glow."""
        g = vgrad((U, U), top, bottom)
        m = Image.new("L", (U, U), 0)
        ImageDraw.Draw(m).ellipse([cx - px(r_out), cy - px(r_out), cx + px(r_out), cy + px(r_out)],
                                  outline=255, width=px(width))
        if glow:
            gm = m.filter(ImageFilter.GaussianBlur(radius=glow * K))
            gl = Image.new("RGBA", (U, U), (60, 235, 255, 0))
            gl.putalpha(gm.point(lambda v: min(255, int(v * 1.6))))
            lens.alpha_composite(gl)
        g.putalpha(m)
        lens.alpha_composite(g)

    # outer brushed-silver ring
    ring(292, 46, (214, 224, 236), (96, 108, 124))
    # bright top-left highlight on silver ring
    hl = layer()
    dd = ImageDraw.Draw(hl)
    dd.arc([cx - px(292), cy - px(292), cx + px(292), cy + px(292)], 185, 300,
           fill=(255, 255, 255, 220), width=px(12))
    dd.arc([cx - px(270), cy - px(270), cx + px(270), cy + px(270)], 190, 290,
           fill=(200, 225, 250, 150), width=px(6))
    dd.arc([cx - px(292), cy - px(292), cx + px(292), cy + px(292)], 20, 120,
           fill=(30, 42, 60, 190), width=px(12))
    lens.alpha_composite(blur(hl, 1.2))

    # glowing cyan ring
    ring(262, 13, (120, 250, 255), (0, 190, 225), glow=13)
    ring(262, 6, (225, 255, 255), (90, 235, 250))

    # dark bezel ring
    ring(248, 46, (40, 54, 74), (12, 19, 30))
    # inner silver ring
    ring(214, 15, (206, 216, 228), (84, 96, 112))

    # dark glass
    gm = circle_mask(px(204))
    glass = radial((U, U), cx - px(30), cy - px(30), px(260), (62, 86, 122), (10, 16, 26))
    glass.putalpha(gm)
    lens.alpha_composite(glass)

    # aperture blades
    ap = layer()
    ad = ImageDraw.Draw(ap)
    blades = 8
    ir = px(150)
    for i in range(blades):
        a = math.radians(i * 360 / blades)
        # blade: chord-like petal from rim toward center
        pts = []
        for j in range(0, 21):
            t = j / 20
            ang = a + t * math.radians(105)
            rr = ir * (1 - 0.18 * t)
            pts.append((cx + rr * math.cos(ang), cy + rr * math.sin(ang)))
        pts.append((cx + ir * 0.32 * math.cos(a + math.radians(150)),
                    cy + ir * 0.32 * math.sin(a + math.radians(150))))
        col = (128 + (i % 2) * 22, 158 + (i % 2) * 22, 198 + (i % 2) * 18, 255)
        ad.polygon(pts, fill=col, outline=(26, 40, 62, 220))
    ap.putalpha(Image.composite(ap.getchannel("A"), Image.new("L", (U, U), 0), gm))
    lens.alpha_composite(ap)

    # iris opening
    iris = layer()
    ImageDraw.Draw(iris).ellipse([cx - px(42), cy - px(38), cx + px(38), cy + px(42)],
                                 fill=(14, 34, 52, 255))
    ImageDraw.Draw(iris).ellipse([cx - px(24), cy - px(28), cx + px(22), cy + px(18)],
                                 fill=(40, 96, 120, 255))
    lens.alpha_composite(blur(iris, 1.5))

    # glass highlights
    gl = layer()
    gd = ImageDraw.Draw(gl)
    gd.ellipse([cx - px(150), cy - px(165), cx - px(20), cy - px(45)],
               fill=(200, 228, 255, 120))
    lens.alpha_composite(blur(gl, 16))
    gl2 = layer()
    ImageDraw.Draw(gl2).ellipse([cx + px(70), cy + px(80), cx + px(120), cy + px(130)],
                                fill=(120, 240, 255, 120))
    lens.alpha_composite(blur(gl2, 10))

    # ---------- dial marks on bezel ----------
    marks = layer()
    md = ImageDraw.Draw(marks)
    for i, deg in enumerate(range(-82, 6, 11)):
        a = math.radians(deg)
        r1 = px(240)
        r2 = px(218 if i % 3 else 206)
        md.line([(cx + r1 * math.cos(a), cy + r1 * math.sin(a)),
                 (cx + r2 * math.cos(a), cy + r2 * math.sin(a))],
                fill=(235, 244, 255, 235), width=px(5))
    a = math.radians(14)
    md.line([(cx + px(240) * math.cos(a), cy + px(240) * math.sin(a)),
             (cx + px(190) * math.cos(a), cy + px(190) * math.sin(a))],
            fill=(235, 244, 255, 235), width=px(6))
    lens.alpha_composite(blur(marks, 0.8))

    # ---------- zoom bracket symbol (upper right of the ring) ----------
    zoom = layer()
    zd = ImageDraw.Draw(zoom)
    zx, zy, ang = cx + px(152), cy - px(152), math.radians(-48)

    def rot(x, y):
        return (zx + x * math.cos(ang) - y * math.sin(ang),
                zy + x * math.sin(ang) + y * math.cos(ang))

    box = [rot(-30, -30), rot(30, -30), rot(30, 30), rot(-30, 30)]
    zd.line([box[0], box[1], box[2], box[3], box[0]], fill=(90, 245, 255, 255), width=px(8), joint="curve")
    zd.line([rot(-10, -12), rot(8, -12), rot(8, 10)], fill=(90, 245, 255, 255), width=px(8), joint="curve")
    zd.line([rot(-12, 14), rot(-12, -4)], fill=(90, 245, 255, 255), width=px(8))
    lens.alpha_composite(zoom)
    lens.alpha_composite(blur(zoom, 8).point(lambda v: int(v * 0.7)))

    # ---------- corner brackets (lower right on bezel) ----------
    cb = layer()
    cd = ImageDraw.Draw(cb)
    s = px(20)
    # top-left corner bracket
    bx, by = cx + px(92), cy + px(104)
    cd.line([(bx, by + s), (bx, by), (bx + s, by)],
            fill=(230, 242, 255, 235), width=px(7), joint="curve")
    # bottom-right corner bracket
    bx, by = cx + px(148), cy + px(160)
    cd.line([(bx - s, by), (bx, by), (bx, by - s)],
            fill=(230, 242, 255, 235), width=px(7), joint="curve")
    lens.alpha_composite(blur(cb, 0.8))

    # clip lens layer softly to the tile, then add
    canvas.alpha_composite(lens)

    # ---------- text ----------
    text = "Look Zoom"
    size = px(112)
    font = ImageFont.truetype(FONT, size)
    tl = layer()
    td = ImageDraw.Draw(tl)
    # fit to tile width ~ 82%
    target = px(700)
    box = td.textbbox((0, 0), text, font=font)
    scale = target / (box[2] - box[0])
    font = ImageFont.truetype(FONT, int(size * scale))
    box = td.textbbox((0, 0), text, font=font)
    tw, th = box[2] - box[0], box[3] - box[1]
    tx = (U - tw) // 2 - box[0]
    ty = px(842) - th // 2 - box[1]
    td.text((tx, ty), text, font=font, fill=(255, 255, 255, 255))
    glow = tl.filter(ImageFilter.GaussianBlur(radius=px(10)))
    glow_layer = layer()
    glow_layer.alpha_composite(glow)
    glow_layer.putalpha(glow.getchannel("A").point(lambda v: min(255, int(v * 1.3))))
    cyan_tint = Image.new("RGBA", (U, U), (150, 225, 255, 0))
    cyan_tint.putalpha(Image.composite(glow_layer.getchannel("A"),
                                       Image.new("L", (U, U), 0), tile_mask))
    canvas.alpha_composite(blur(cyan_tint, 14))
    canvas.alpha_composite(tl)

    # keep the opaque area inside the rounded tile
    canvas.putalpha(Image.composite(canvas.getchannel("A"), Image.new("L", (U, U), 0), tile_mask))

    master = Image.new("RGBA", (U, U), (14, 30, 56, 255))
    master.alpha_composite(canvas)
    # fill the corners outside the rounded tile so launcher masks look clean
    navy = vgrad((U, U), (20, 44, 78), (9, 21, 42))
    back = Image.new("RGBA", (U, U), (0, 0, 0, 0))
    back.alpha_composite(navy)
    back.alpha_composite(master)
    master = back.resize((1024, 1024), Image.LANCZOS).convert("RGB")
    os.makedirs(os.path.join(ROOT, "tools"), exist_ok=True)
    master.save(os.path.join(ROOT, "tools", "ic_launcher_master.png"))

    for name, size in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
        folder = os.path.join(RES, "mipmap-" + name)
        os.makedirs(folder, exist_ok=True)
        master.resize((size, size), Image.LANCZOS).save(os.path.join(folder, "ic_launcher.png"))
    print("ok")


if __name__ == "__main__":
    main()
