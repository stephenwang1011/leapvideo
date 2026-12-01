"""Run against a test emulator with this app and an already imported video."""
import io
import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image, ImageStat, ImageChops

serial = sys.argv[1]
out = Path(sys.argv[2])
out.mkdir(exist_ok=True, parents=True)
checks = []
directions = ["前方", "后方", "左侧", "右侧"]


def adb(*args, binary=False):
    result = subprocess.run(["adb", "-s", serial, *args], capture_output=True, check=True)
    return result.stdout if binary else result.stdout.decode("utf-8", errors="replace")


def nodes():
    for attempt in range(3):
        try:
            adb("shell", "uiautomator", "dump", "/sdcard/leap-ui.xml")
            return list(ET.fromstring(adb("shell", "cat", "/sdcard/leap-ui.xml")).iter("node"))
        except subprocess.CalledProcessError:
            if attempt == 2:
                raise
            time.sleep(.5)


def find(desc=None, text=None):
    for node in nodes():
        if (desc is None or node.get("content-desc") == desc) and (text is None or node.get("text") == text):
            return node
    raise AssertionError(f"Missing control: {desc or text}")


def bounds(node):
    return [int(v) for v in re.findall(r"\d+", node.get("bounds"))]


def tap(x, y):
    adb("shell", "input", "tap", str(round(x)), str(round(y)))
    time.sleep(.45)


def click(desc=None, text=None):
    x1,y1,x2,y2 = bounds(find(desc, text))
    tap((x1+x2)/2, (y1+y2)/2)


def screenshot(name):
    image = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")
    image.save(out / f"device-{name}.png")
    return image


def picture(name):
    shot = screenshot(name)
    area = shot.crop(bounds(find(desc="四目视频画面")))
    assert sum(ImageStat.Stat(area).stddev) > 60, f"Blank video: {name}"
    return area


def check(label):
    checks.append(label)
    print("PASS:", label, flush=True)


# The emulator has no navigation bar. Pause before asking UIAutomator for an idle hierarchy.
adb("shell", "am", "force-stop", "com.leapvideo.player")
adb("shell", "am", "start", "-n", "com.leapvideo.player/.MainActivity", "-a", "android.intent.action.MAIN")
time.sleep(2)
size = [int(v) for v in re.findall(r"\d+", adb("shell", "wm", "size"))][-2:]
density = int(re.findall(r"\d+", adb("shell", "wm", "density"))[-1]) / 160
pause = next((n for n in nodes() if n.get("content-desc") == "暂停"), None)
if pause is not None:
    x1,y1,x2,y2=bounds(pause); tap((x1+x2)/2,(y1+y2)/2)
assert find(desc="播放").get("enabled") == "true"
check("Cached video opens and pauses")
click(desc="四目总览")
corrected = picture("tablet-grid")
check("Tablet overview renders nonblank video")

for index in range(4):
    x1,y1,x2,y2 = bounds(find(desc="四目视频画面"))
    w = min(x2-x1,(y2-y1)*1.25)
    h = w/1.25
    left=x1+(x2-x1-w)/2
    top=y1+(y2-y1-h)/2
    tap(left+(index%2+.5)*w/2, top+(index//2+.5)*h/2)
    assert find(desc=f"放大{directions[index]}").get("selected") == "true"
    picture(f"tablet-single-{index+1}")
    click(desc="四目总览")
    check(f"Tap quadrant {index+1}, enlarge, return to overview")

click(desc="鱼眼校正")
raw = picture("tablet-raw")
assert sum(ImageStat.Stat(ImageChops.difference(corrected,raw)).mean) > 12
click(desc="鱼眼校正")
check("Raw and corrected views visibly differ on the same paused frame")

seek = next(n for n in nodes() if n.get("class") == "android.widget.SeekBar")
x1,y1,x2,y2 = bounds(seek)
tap((x1+x2)/2,(y1+y2)/2)
assert any(n.get("text") in {"01:28","01:29"} for n in nodes())
check("Seek to midpoint of the 02:57 clip")
play = find(desc="播放")
x1,y1,x2,y2=bounds(play)
tap((x1+x2)/2,(y1+y2)/2)
time.sleep(1.5)
tap((x1+x2)/2,(y1+y2)/2)
assert find(desc="播放").get("enabled") == "true"
check("Resume and pause after seeking")

click(desc="放大前方")
before = picture("tablet-before-pan")
x1,y1,x2,y2=bounds(find(desc="四目视频画面"))
adb("shell","input","swipe",str((x1+x2)//2),str((y1+y2)//2),str((x1+x2)//2+180),str((y1+y2)//2),"500")
time.sleep(.5)
after = picture("tablet-after-pan")
assert sum(ImageStat.Stat(ImageChops.difference(before,after)).mean) > 8
check("Drag changes the rectified viewing direction")

click(desc="校正参数")
assert find(text="校正参数") is not None
click(text="重置此镜头")
click(text="完成")
check("Calibration dialog opens and current lens resets")
click(desc="四目总览")

adb("shell","wm","size","1080x2400")
adb("shell","wm","density","420")
time.sleep(2)
phone=picture("phone-portrait")
shot=screenshot("phone-portrait-full")
assert shot.height > shot.width
phone_nodes=nodes()
for desc in ["四目总览","鱼眼校正","屏幕方向","校正参数","打开视频"]:
    x1,y1,x2,y2=bounds(next(n for n in phone_nodes if n.get("content-desc")==desc))
    assert 0 <= x1 < x2 <= shot.width
check("Phone portrait controls and video fit at 1080x2400 / 420 dpi")
click(desc="屏幕方向")
click(text="横屏")
time.sleep(1)
shot=screenshot("phone-landscape")
assert shot.width > shot.height
picture("phone-landscape-video")
check("Phone landscape rotation retains nonblank video")

adb("shell","wm","size","1920x1200")
adb("shell","wm","density","240")
time.sleep(1)
click(desc="屏幕方向")
click(text="自动旋转")
time.sleep(1)
picture("tablet-final")
result={"passed":True,"device":serial,"checks":checks,"limits":["Emulator/API 31; physical tablet performance not measured", "Pinch gesture not injected by this test"]}
(out/"ui-smoke.json").write_text(json.dumps(result,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")
print(json.dumps(result,ensure_ascii=False,indent=2))
