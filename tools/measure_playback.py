"""Bounded physical-device playback check; never changes display or calibration settings."""
import io
import json
import re
import shlex
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image

serial, folder = sys.argv[1:3]
out = Path(folder)
out.mkdir(parents=True, exist_ok=True)


def adb(*args, binary=False):
    data = subprocess.run(["adb", "-s", serial, *args], capture_output=True, check=True).stdout
    return data if binary else data.decode("utf-8", errors="replace")


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/leap-playback.xml")
    return list(ET.fromstring(adb("shell", "cat", "/sdcard/leap-playback.xml")).iter("node"))


def tap(x, y):
    adb("shell", "input", "tap", str(round(x)), str(round(y)))
    time.sleep(.35)


def point(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
    return (x1+x2)/2, (y1+y2)/2


def capture(name):
    im = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")
    im.save(out / f"{name}.png")
    small = im.copy(); small.thumbnail((960, 960)); small.save(out / f"{name}-small.png")
    return im.size


adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
if "--current" in sys.argv[3:]:
    launch = "Existing foreground activity; no cold launch measurement"
else:
    adb("shell", "am", "force-stop", "com.leapvideo.player")
    launch = adb("shell", "am", "start", "-W", "-n", "com.leapvideo.player/.MainActivity")
    time.sleep(2)
w, h = capture("phone-launch")
density = int(re.findall(r"\d+", adb("shell", "wm", "density"))[-1])/160
pause=next((n for n in nodes() if n.get("content-desc")=="暂停"),None)
if pause is not None:
    tap(*point(pause))
ui = nodes()
play = next(n for n in ui if n.get("content-desc") == "播放")
assert play.get("enabled") == "true"
tap(*point(next(n for n in ui if n.get("content-desc") == "放大前方")))
ui = nodes()
mode = next(n for n in ui if n.get("content-desc") == "鱼眼校正")
if mode.get("checked") != "true":
    tap(*point(mode))
seek = next(n for n in ui if n.get("class") == "android.widget.SeekBar")
x1, y1, x2, y2 = map(int, re.findall(r"\d+", seek.get("bounds")))
tap(x1+16*density, (y1+y2)/2)
capture("phone-paused-start")
layers = adb("shell", "dumpsys", "SurfaceFlinger", "--list").splitlines()
layer = next((line.strip() for line in layers if "com.leapvideo.player" in line
              and "SurfaceView" in line and "(BLAST)" in line), "")
if layer.startswith("RequestedLayerState{"):
    layer = layer.split("{", 1)[1].split(" parentId=", 1)[0]


def latency():
    if not layer:
        return []
    raw = adb("shell", "dumpsys", "SurfaceFlinger", "--latency", shlex.quote(layer))
    rows = []
    for line in raw.splitlines():
        values = line.split()
        if len(values) == 3 and all(v.isdigit() for v in values):
            t = int(values[1])
            if 0 < t < 2**63-1:
                rows.append(t)
    return rows


prior = latency()
cutoff = max(prior, default=0)
timestamps = set()
play_point = point(play)
tap(*play_point)
start = time.monotonic()
for _ in range(3):
    time.sleep(4)
    timestamps.update(t for t in latency() if t > cutoff)
elapsed = time.monotonic()-start
tap(*play_point)
ui = nodes()
assert any(n.get("content-desc") == "播放" for n in ui), "Playback did not pause"
times = [n.get("text") for n in ui if re.fullmatch(r"\d{2}:\d{2}", n.get("text", ""))]
assert any(t not in {"00:00", "02:57"} for t in times), "Playback time did not advance"
capture("phone-paused-end")
ordered = sorted(timestamps)
intervals = sorted((b-a)/1e6 for a, b in zip(ordered, ordered[1:]))
record = {"device": serial, "launch": launch, "sample_seconds": elapsed,
          "ui_times_after_sample": times, "play_and_pause_passed": True,
          "layer": layer, "presentation_timestamps": len(ordered),
          "observed_presentation_fps": (len(ordered)-1)*1e9/(ordered[-1]-ordered[0]) if len(ordered)>1 else None,
          "p95_present_interval_ms": intervals[int((len(intervals)-1)*.95)] if intervals else None,
          "limit": "Short single-device sample. No sustained thermal or vehicle-tablet performance claim; missing SurfaceFlinger timestamps mean FPS is unmeasured."}
(out / "phone-playback.json").write_text(json.dumps(record, ensure_ascii=False, indent=2)+"\n", encoding="utf-8")
log = adb("logcat", "-d", "-s", "LeapVideo:I", "AndroidRuntime:E")
(out / "phone-render-log.txt").write_text("\n".join(log.splitlines()[-100:])+"\n", encoding="utf-8")
print(json.dumps(record, ensure_ascii=False, indent=2), flush=True)
