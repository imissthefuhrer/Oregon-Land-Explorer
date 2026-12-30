"""Catch missing Android pattern images or invisible routes before publication."""
from pathlib import Path
import sys
from PIL import Image, ImageColor

def check(root, view, required):
    image = Image.open(root / (view + ".png")).convert("RGB")
    histogram = image.getcolors(image.width * image.height)
    for color, minimum, tolerance in required:
        r, g, b = ImageColor.getrgb("#" + color)
        count = sum(n for n, (x, y, z) in histogram
                    if max(abs(x-r), abs(y-g), abs(z-b)) <= tolerance)
        print(view, color, count)
        if count < minimum:
            raise ValueError(f"{view} missing expected {color} pixels")

if __name__ == "__main__":
    root = Path(sys.argv[1])
    check(root, "coffee", [("9ACB88", 500, 10), ("368F9E", 8, 32), ("488B49", 8, 28)])
    check(root, "farms", [("D9B477", 500, 10), ("659B59", 100, 12)])
    check(root, "forest", [("39753D", 100, 16), ("67452C", 25, 15), ("E00089", 40, 22)])
    check(root, "snow", [("E00089", 100, 22)])
    check(root, "legend", [("E00089", 20, 20), ("008D83", 20, 20)])
    check(root, "cover", [("9ACB88", 50, 10)])
    snow = Image.open(root / "snow.png").convert("RGB")
    middle = snow.crop((snow.width//4, snow.height//3, 3*snow.width//4, 2*snow.height//3))
    if sum(n for n, (r, g, b) in middle.getcolors(middle.width*middle.height)
           if b > r+15) < middle.width*middle.height//4:
        raise ValueError("Expected the blue snow overlay around Mt Hood")
