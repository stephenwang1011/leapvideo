"""Run after library_device.py setup and granting Download/LeapLibrary via DocumentsUI."""
import io
import json
import re
import time
from PIL import Image, ImageStat
from library_device import adb, nodes, click, snapshot, OUT

checks = []

def check(condition, label):
    assert condition, label
    checks.append(label)
    print("PASS:", label, flush=True)

def texts():
    return [n.get("text") for n in nodes()]

def clips():
    return [n.get("content-desc")[5:] for n in nodes() if n.get("content-desc", "").startswith("播放录像 ")]

click("行车录像")
check(clips() == ["2026-11-30_120000.mp4", "2026-11-29_090000.mp4", "clip.mp4"], "Drive clips newest first; unrelated and empty files excluded")
check(all(d in texts() for d in ["2026-11-30", "2026-11-29", "2026-11-28"]), "Filename and parent-folder dates grouped")
click("录像日期")
click("2026-11-29")
check(clips() == ["2026-11-29_090000.mp4"], "Date filter selects one drive day")
snapshot("drive-filtered")
click("哨兵录像")
check(clips() == ["2026-11-30_140000.mp4", "2026-11-27_080000.mp4"], "Sentinel category isolated and newest first")
snapshot("sentinel")
adb("shell", "am", "force-stop", "com.leapvideo.player")
adb("shell", "am", "start", "-n", "com.leapvideo.player/.MainActivity")
time.sleep(2)
click("打开视频")
check(clips() == ["2026-11-30_140000.mp4", "2026-11-27_080000.mp4"], "Folder grant and selected category survive process restart")

for width, height, density in [(2560, 1600, 320), (1440, 2400, 560), (3200, 1440, 560)]:
    adb("shell", "wm", "size", f"{width}x{height}")
    adb("shell", "wm", "density", str(density))
    time.sleep(2)
    if not any(n.get("content-desc") == "录像列表" for n in nodes()):
        click("打开视频")
    actual = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p"))).size
    controls = [n for n in nodes() if n.get("clickable") == "true" and n.get("content-desc") in
                ["关闭录像库", "刷新录像", "连接录像目录", "行车录像", "哨兵录像", "录像日期"]]
    check(len(controls) == 6 and all(0 <= int(re.findall(r"\d+", n.get("bounds"))[2]) <= actual[0]
                                  and 0 <= int(re.findall(r"\d+", n.get("bounds"))[3]) <= actual[1]
                                  for n in controls), f"Library controls fit {width}x{height}")
    snapshot(f"library-{width}x{height}")
adb("shell", "wm", "size", "1920x1200")
adb("shell", "wm", "density", "240")
time.sleep(2)
if not any(n.get("content-desc") == "录像列表" for n in nodes()):
    click("打开视频")
click("播放录像 2026-11-30_140000.mp4")
time.sleep(2)
values = nodes()
check(any("2026-11-30_140000.mp4" in n.get("text", "") for n in values)
      and any(n.get("content-desc") == "播放" and n.get("enabled") == "true" for n in values), "Selected SAF recording imports and finishes playback")
shot = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p"))).convert("RGB")
stage = next(n for n in values if n.get("content-desc") == "四目视频画面")
area = shot.crop(tuple(map(int, re.findall(r"\d+", stage.get("bounds")))))
check(sum(ImageStat.Stat(area).stddev) > 60, "Selected recording produces nonblank decoded pixels")
snapshot("selected-playback")
click("打开视频")
click("连接录像目录")
click("连接录像 U 盘")
for _ in range(6):
    if any(n.get("content-desc") == "录像列表" for n in nodes()):
        break
    adb("shell", "input", "keyevent", "4")
    time.sleep(1)
check("无法播放视频" not in texts() and len(clips()) == 2, "Cancel directory picker after playback completion preserves library without decoder error")

adb("shell", "cmd", "uimode", "car", "yes")
adb("shell", "am", "force-stop", "com.leapvideo.player")
adb("shell", "am", "start", "-n", "com.leapvideo.player/.MainActivity")
time.sleep(2)
check(any(n.get("content-desc") == "录像列表" for n in nodes()), "Car mode opens recording library on launch")
snapshot("car-start")
adb("shell", "cmd", "uimode", "car", "no")
(OUT / "library-check.json").write_text(json.dumps({"passed": True, "device": "emulator-5580/API31",
    "checks": checks, "limits": ["Synthetic MP4 fixtures in actual SAF provider; no physical vehicle storage attached"]}, ensure_ascii=False, indent=2), encoding="utf-8")
