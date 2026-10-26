"""Builds the README's media (docs/media/) from the host renders of the real composables.

    ./gradlew :ui-analytics:testDebugUnitTest -Paaos.showcase=true
    python tools/media/build_readme_media.py            # needs Pillow (pip install pillow)

Inputs (build outputs, never committed):
    ui-analytics/build/outputs/roborazzi/showcase/<name>_NNN.png   animation frames
    ui-analytics/build/outputs/roborazzi/<render>.png              stills from the host tests

Optional: --device <dir> adds the cloud demo run's stills and GIF (suite=demo artifact).
"""
import argparse
import glob
import os
import shutil

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
RENDERS = os.path.join(ROOT, "ui-analytics", "build", "outputs", "roborazzi")
OUT = os.path.join(ROOT, "docs", "media")

ANIMATIONS = {
    # name -> (frames per second, output width)
    "graphs_overlay": (6, 960),
    "graphs_stacked": (6, 960),
    "live_gauges": (5, 960),
}

STILLS = [
    "graphs_stacked",
    "graphs_overlay",
    "cockpit_live_parked",
    "home_overview_parked",
    "cockpit_diagnostics_health_report",
    "cockpit_trips_computer",
    "cockpit_trip_trends_score",
    "drivers_parked",
    "activity_log",
]


def scaled(img, width):
    img = img.convert("RGB")
    if img.width <= width:
        return img
    return img.resize((width, round(img.height * width / img.width)), Image.LANCZOS)


def build_gif(name, fps, width):
    frames = sorted(glob.glob(os.path.join(RENDERS, "showcase", name + "_*.png")))
    if not frames:
        print("skip %s: no frames (run with -Paaos.showcase=true)" % name)
        return
    images = [scaled(Image.open(f), width) for f in frames]
    # One shared adaptive palette keeps colours stable from frame to frame (no shimmer).
    palette = images[len(images) // 2].quantize(colors=128, method=Image.Quantize.MEDIANCUT)
    quantized = [im.quantize(palette=palette, dither=Image.Dither.NONE) for im in images]
    path = os.path.join(OUT, name + ".gif")
    quantized[0].save(path, save_all=True, append_images=quantized[1:], duration=int(1000 / fps), loop=0, optimize=True)
    print("wrote %s (%d frames, %d KB)" % (path, len(images), os.path.getsize(path) // 1024))


def copy_still(name, src_dir, width=1240, out_name=None):
    src = os.path.join(src_dir, name + ".png")
    if not os.path.exists(src):
        print("skip still %s: not rendered" % name)
        return
    path = os.path.join(OUT, (out_name or name) + ".png")
    scaled(Image.open(src), width).save(path, optimize=True)
    print("wrote %s (%d KB)" % (path, os.path.getsize(path) // 1024))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--device", help="unzipped device-demo-video artifact directory")
    args = parser.parse_args()
    os.makedirs(OUT, exist_ok=True)
    for name, (fps, width) in ANIMATIONS.items():
        build_gif(name, fps, width)
    for name in STILLS:
        copy_still(name, RENDERS)
    if args.device:
        demo = os.path.join(args.device, "demo")
        for src in sorted(glob.glob(os.path.join(demo, "*.png"))):
            stem = os.path.splitext(os.path.basename(src))[0]
            copy_still(stem, demo, width=1100, out_name="device_" + stem.split("-", 1)[-1])
        gif = os.path.join(demo, "aurocopilot-demo.gif")
        if os.path.exists(gif):
            shutil.copyfile(gif, os.path.join(OUT, "device_demo.gif"))
            print("copied device demo GIF (%d KB)" % (os.path.getsize(gif) // 1024))


if __name__ == "__main__":
    main()
