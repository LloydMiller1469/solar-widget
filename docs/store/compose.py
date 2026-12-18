"""Lays out Play Store phone screenshots: 1080 x 1920 PNG (9:16, no alpha), headline + framed screen."""
import io
import sys
import cairocffi as cairo
from PIL import Image, ImageDraw, ImageFont, ImageFilter

W, H = 1080, 1920
FONT = "/usr/share/fonts/opentype/inter/"
GREEN_DARK = (30, 46, 18)
GREEN = (76, 102, 43)
MUTED = (84, 94, 74)

def font(name, size):
    return ImageFont.truetype(FONT + name, size)

def wrap(draw, text, f, width):
    lines = []
    for para in text.split("\n"):          # "\n" forces a break where it reads best
        cur = ""
        for w in para.split():
            t = (cur + " " + w).strip()
            if draw.textlength(t, font=f) <= width:
                cur = t
            else:
                lines.append(cur); cur = w
        lines.append(cur)
    return lines

PHONE_TOP = 128 + 2 * 98 + 18 + 54 + 64   # the same on every slide, room for a two-line headline

def background(dark=False):
    """A soft vertical wash with a warm sun glow top right (drawn with cairo)."""
    s = cairo.ImageSurface(cairo.FORMAT_RGB24, W, H)
    c = cairo.Context(s)
    g = cairo.LinearGradient(0, 0, 0, H)
    if dark:
        g.add_color_stop_rgb(0, 0.09, 0.12, 0.07); g.add_color_stop_rgb(1, 0.05, 0.07, 0.04)
    else:
        g.add_color_stop_rgb(0, 0.945, 0.957, 0.906); g.add_color_stop_rgb(1, 0.878, 0.918, 0.808)
    c.set_source(g); c.paint()
    r = cairo.RadialGradient(W * 0.86, 120, 10, W * 0.86, 120, 520)
    if dark:
        r.add_color_stop_rgba(0, 0.98, 0.78, 0.30, 0.22); r.add_color_stop_rgba(1, 0.98, 0.78, 0.30, 0)
    else:
        r.add_color_stop_rgba(0, 1.0, 0.82, 0.35, 0.45); r.add_color_stop_rgba(1, 1.0, 0.82, 0.35, 0)
    c.set_source(r); c.paint()
    return Image.frombuffer("RGBA", (W, H), bytes(s.get_data()), "raw", "BGRA", s.get_stride(), 1).convert("RGB")

def rounded_mask(size, radius):
    w, h = size
    s = cairo.ImageSurface(cairo.FORMAT_A8, w, h)
    c = cairo.Context(s)
    c.new_sub_path()
    c.arc(w - radius, radius, radius, -1.5708, 0)
    c.arc(w - radius, h - radius, radius, 0, 1.5708)
    c.arc(radius, h - radius, radius, 1.5708, 3.1416)
    c.arc(radius, radius, radius, 3.1416, 4.7124)
    c.close_path(); c.set_source_rgba(0, 0, 0, 1); c.fill()
    stride = s.get_stride()
    data = bytes(s.get_data())
    return Image.frombuffer("L", (w, h), data, "raw", "L", stride, 1).copy()

def phone(shot, width, crop_top=0):
    """The screen in a slim dark bezel."""
    img = Image.open(shot).convert("RGB")
    if crop_top:
        img = img.crop((0, crop_top, img.width, img.height))
    k = width / img.width
    img = img.resize((width, round(img.height * k)), Image.LANCZOS)
    bez = 16
    fw, fh = width + 2 * bez, img.height + 2 * bez
    frame = Image.new("RGB", (fw, fh), (24, 26, 22))
    frame.paste(img, (bez, bez), rounded_mask(img.size, 46))
    return frame, rounded_mask((fw, fh), 62)

def compose(shot, title, sub, out, dark=False, crop_top=0, phone_top=0):
    bg = background(dark)
    d = ImageDraw.Draw(bg)
    tf, sf = font("InterDisplay-Bold.otf", 84), font("Inter-Medium.otf", 40)
    tl, sl = wrap(d, title, tf, 930), wrap(d, sub, sf, 900)
    block = 98 * len(tl) + 18 + 54 * len(sl)
    y = 128 + (98 * 2 + 18 + 54 - block) // 2   # centre the words above the phone
    for line in tl:
        d.text((W / 2, y), line, font=tf, fill=(236, 243, 226) if dark else GREEN_DARK, anchor="ma")
        y += 98
    y += 18
    for line in sl:
        d.text((W / 2, y), line, font=sf, fill=(178, 192, 160) if dark else MUTED, anchor="ma")
        y += 54
    frame, mask = phone(shot, 790, crop_top)
    x = (W - frame.width) // 2
    top = phone_top or PHONE_TOP
    # Soft shadow under the phone.
    sh = Image.new("L", (W, H), 0)
    sh.paste(mask.point(lambda v: v * 0.5), (x, top + 24))
    sh = sh.resize((W // 4, H // 4)).filter(ImageFilter.GaussianBlur(10)).resize((W, H))
    bg = Image.composite(Image.new("RGB", (W, H), (0, 0, 0)), bg, sh.point(lambda v: v * (0.5 if dark else 0.28)))
    bg.paste(frame, (x, top), mask)
    bg.save(out, "PNG")

if __name__ == "__main__":
    compose(*sys.argv[1:4], sys.argv[4])


def compose_outage(home_shot, shade_shot, title, sub, out):
    """The outage Home screen with the real countdown notification floating over the top of it."""
    compose(home_shot, title, sub, out)
    bg = Image.open(out).convert("RGB")
    card = Image.open(shade_shot).convert("RGB").crop((40, 712, 1040, 1164))
    k = 940 / card.width
    card = card.resize((940, round(card.height * k)), Image.LANCZOS)
    mask = rounded_mask(card.size, 44)
    x = (W - card.width) // 2
    # Sit it over the phone's top edge, like a notification arriving.
    # Over the Live diagram, below the battery card (the screen is shown at 790/1080 scale).
    top = PHONE_TOP + 16 + round(860 * 790 / 1080)
    sh = Image.new("L", (W, H), 0)
    sh.paste(mask.point(lambda v: v * 0.6), (x, top + 18))
    sh = sh.resize((W // 4, H // 4)).filter(ImageFilter.GaussianBlur(8)).resize((W, H))
    bg = Image.composite(Image.new("RGB", (W, H), (0, 0, 0)), bg, sh.point(lambda v: v * 0.4))
    bg.paste(card, (x, top), mask)
    bg.save(out, "PNG")
