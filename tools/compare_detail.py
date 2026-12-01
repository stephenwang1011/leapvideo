"""Capture equal-frame detail comparisons on a dedicated test emulator."""
import io
import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image, ImageChops, ImageStat

serial, folder = sys.argv[1:3]
out = Path(folder)
out.mkdir(parents=True, exist_ok=True)
baseline = Path(sys.argv[3]) if len(sys.argv) > 3 else None


def adb(*args, binary=False):
    data = subprocess.run(["adb", "-s", serial, *args], capture_output=True, check=True).stdout
    return data if binary else data.decode("utf-8", errors="replace")


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/leap-detail.xml")
    return list(ET.fromstring(adb("shell", "cat", "/sdcard/leap-detail.xml")).iter("node"))


def find(desc=None, text=None):
    return next(n for n in nodes() if (desc is None or n.get("content-desc") == desc)
                and (text is None or n.get("text") == text))


def bounds(node):
    return [int(v) for v in re.findall(r"\d+", node.get("bounds"))]


def tap(x, y):
    adb("shell", "input", "tap", str(round(x)), str(round(y)))
    time.sleep(.4)


def click(desc=None, text=None):
    x1, y1, x2, y2 = bounds(find(desc, text))
    tap((x1 + x2) / 2, (y1 + y2) / 2)


def switch(desc, enabled):
    node = find(desc=desc)
    if (node.get("checked") == "true") != enabled:
        x1, y1, x2, y2 = bounds(node)
        tap((x1 + x2) / 2, (y1 + y2) / 2)


def capture(name):
    image = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")
    image.save(out / f"{name}-screen.png")
    x1, y1, x2, y2 = bounds(find(desc="四目视频画面"))
    w = min(x2 - x1, (y2 - y1) * 1.25)
    h = w / 1.25
    region = tuple(round(v) for v in (x1 + (x2-x1-w)/2+1, y1 + (y2-y1-h)/2+1,
                                      x1 + (x2-x1+w)/2-1, y1 + (y2-y1+h)/2-1))
    crop = image.crop(region)
    crop.save(out / f"{name}.png")
    assert sum(ImageStat.Stat(crop).stddev) > 60, "Blank picture"
    return crop


adb("shell", "am", "force-stop", "com.leapvideo.player")
adb("shell", "am", "start", "-n", "com.leapvideo.player/.MainActivity")
time.sleep(2)
size = [int(v) for v in re.findall(r"\d+", adb("shell", "wm", "size"))][-2:]
density = int(re.findall(r"\d+", adb("shell", "wm", "density"))[-1]) / 160
pause=next((n for n in nodes() if n.get("content-desc")=="暂停"),None)
if pause is not None:
    x1,y1,x2,y2=bounds(pause);tap((x1+x2)/2,(y1+y2)/2)
assert find(desc="播放").get("enabled") == "true"
switch("鱼眼校正", True)
seek = next(n for n in nodes() if n.get("class") == "android.widget.SeekBar")
x1, y1, x2, y2 = bounds(seek)
tap(x1+16*density, (y1+y2)/2)
assert find(text="00:00") is not None
records = []
for index, direction in enumerate(["前方", "后方", "左侧", "右侧"]):
    click(desc="放大"+direction)
    click(desc="校正参数")
    switch("单目高清采样", True)
    bar = find(desc="细节增强")
    x1, y1, x2, y2 = bounds(bar)
    tap(x1+16*density+(x2-x1-32*density)*.45, (y1+y2)/2)
    click(text="重置此镜头")
    click(text="完成")
    name = f"lens-{index+1}"
    crop = capture(name)
    record = {"direction": direction, "size": crop.size, "rendered": True}
    if baseline:
        old = Image.open(baseline / f"{name}.png").convert("RGB")
        assert old.size == crop.size, "Framing dimensions changed"
        delta = ImageStat.Stat(ImageChops.difference(old, crop)).mean
        record["mean_absolute_rgb_change"] = delta
        assert .01 < sum(delta)/3 < 8, ("Unexpected change or unmodified shader", delta)
        # Record visible differences; without ground truth these are not a quality score.
        pair = Image.new("RGB", (crop.width*2, crop.height))
        pair.paste(old, (0, 0)); pair.paste(crop, (crop.width, 0))
        pair.save(out / f"{name}-before-after.png")
    records.append(record)
    print("PASS:", direction, record, flush=True)

switch("鱼眼校正", False)
raw = capture("raw-enabled")
click(desc="校正参数"); switch("单目高清采样", False); click(text="完成")
raw_off = capture("raw-disabled")
# The separate Canvas direction badge can change antialiasing when the dialog closes.
# Compare only video pixels below that overlay.
video_region = (0, round(48*density), raw.width, raw.height)
assert ImageChops.difference(raw.crop(video_region), raw_off.crop(video_region)).getbbox() is None, "Raw mode was modified"
click(desc="校正参数"); switch("单目高清采样", True); click(text="完成")
switch("鱼眼校正", True)
click(desc="四目总览")
result = {"passed": True, "device": serial, "frame": "00:00", "comparisons": records,
          "raw_mode_unchanged_below_badge": True,
          "limit": "Pixel differences confirm shader changes, not recovered details or plate accuracy."}
(out / "detail-check.json").write_text(json.dumps(result, ensure_ascii=False, indent=2)+"\n", encoding="utf-8")
print(json.dumps(result, ensure_ascii=False, indent=2), flush=True)
