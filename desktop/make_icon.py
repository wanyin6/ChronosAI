"""Export the Chronos sunrise-and-check launcher design as a multi-resolution Windows icon.
Build-time only. Requires Pillow, no image processing library is shipped with the app.
"""
import sys
from pathlib import Path
from PIL import Image, ImageDraw


def make_icon(path):
    image = Image.new("RGBA", (1024, 1024))
    draw = ImageDraw.Draw(image)
    scale = 1024 / 76

    def point(x, y):
        return round((x - 16) * scale), round((y - 16) * scale)

    def curve(a, b, c, d):
        def sample(t):
            return point(*(a[i] * (1 - t) ** 3 + 3 * b[i] * t * (1 - t) ** 2 +
                           3 * c[i] * t * t * (1 - t) + d[i] * t ** 3 for i in range(2)))
        return [sample(i / 60) for i in range(61)]

    background = "#0D4546"
    draw.rounded_rectangle((0, 0, 1023, 1023), radius=232, fill=background)
    draw.ellipse([point(33, 30), point(75, 72)], "#FFCA8B")
    tick = [(43, 45), (53, 54), (67, 40)]
    draw.line([point(*p) for p in tick], fill="#14645E", width=78, joint="curve")
    for x, y in tick:
        draw.ellipse([point(x-2.9, y-2.9), point(x+2.9, y+2.9)], "#14645E")
    draw.polygon(curve((16, 56), (39, 45), (54, 76), (93, 48)) + [point(86, 74), point(22, 74)], background)
    draw.polygon(curve((26, 58), (42, 50), (58, 76), (82, 56)) +
                 curve((82, 56), (70, 80), (46, 59), (26, 64)), "#95DDC5")
    draw.polygon(curve((30, 67), (45, 64), (55, 79), (77, 67)) +
                 curve((77, 67), (61, 88), (43, 67), (30, 67)), "#52B8AB")
    image.save(path, sizes=[(s, s) for s in (16, 20, 24, 32, 40, 48, 64, 128, 256)])


if __name__ == "__main__":
    make_icon(Path(sys.argv[1]))
