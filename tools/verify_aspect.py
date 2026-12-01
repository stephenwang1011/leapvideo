"""Check fitted video geometry at high-resolution phone/tablet sizes on a test emulator."""
import io
import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image, ImageStat

serial, folder = sys.argv[1:3]
out = Path(folder); out.mkdir(parents=True, exist_ok=True)


def adb(*args, binary=False):
    value = subprocess.run(["adb", "-s", serial, *args], capture_output=True, check=True).stdout
    return value if binary else value.decode("utf-8", errors="replace")


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/leap-aspect.xml")
    return list(ET.fromstring(adb("shell", "cat", "/sdcard/leap-aspect.xml")).iter("node"))


def find(desc=None, text=None):
    return next(n for n in nodes() if (desc is None or n.get("content-desc") == desc)
                and (text is None or n.get("text") == text))


def bounds(node): return list(map(int, re.findall(r"\d+", node.get("bounds"))))


def tap(x, y):
    adb("shell", "input", "tap", str(round(x)), str(round(y))); time.sleep(.4)


def click(desc=None, text=None):
    x1, y1, x2, y2 = bounds(find(desc, text)); tap((x1+x2)/2, (y1+y2)/2)


records = []
try:
    for size, dpi in [("3200x1440", 560), ("2560x1600", 320), ("1440x2400", 560)]:
        adb("shell", "am", "force-stop", "com.leapvideo.player")
        adb("shell", "wm", "size", size); adb("shell", "wm", "density", str(dpi))
        adb("shell", "am", "start", "-n", "com.leapvideo.player/.MainActivity")
        time.sleep(2)
        w, h = map(int, size.split("x"))
        pause=next((n for n in nodes() if n.get("content-desc")=="暂停"),None)
        if pause is not None:
            x1,y1,x2,y2=bounds(pause);tap((x1+x2)/2,(y1+y2)/2)
        play=find(desc="播放")
        assert play.get("enabled") == "true"
        mode = find(desc="鱼眼校正")
        if mode.get("checked") != "true": click(desc="鱼眼校正")
        for name, desc in [("grid", "四目总览"), ("front", "放大前方"),
                           ("rear", "放大后方"), ("left", "放大左侧"), ("right", "放大右侧")]:
            click(desc=desc)
            x1, y1, x2, y2 = bounds(find(desc="四目视频画面"))
            image = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")
            image.save(out/f"{size}-{name}.png")
            assert image.size == (w, h), (size, image.size)
            if w > h:
                assert y2-y1 > h*.8, "Landscape controls still consume video height"
                controls=nodes()
                for desc in ["四目总览","鱼眼校正","屏幕方向","校正参数","打开视频",
                             "放大前方","放大后方","放大左侧","放大右侧","播放"]:
                    control=next(n for n in controls if n.get("content-desc")==desc)
                    a,b,c,d=bounds(control)
                    assert x2<=a<c<=w and 0<=b<d<=h, ("Sidebar control is clipped",desc,(a,b,c,d))
            stage = image.crop((x1, y1, x2, y2))
            # Inspect the actual video band at mid-height. Fitted side margins have uniform GL clear color.
            cy = stage.height//2+8  # Avoid the two-pixel separator between grid rows.
            row = [stage.getpixel((x, cy)) for x in range(stage.width)]
            occupied = [x for x, c in enumerate(row) if max(abs(c[i]-(6,8,9)[i]) for i in range(3)) > 7]
            assert occupied, "Blank video"
            expected_w = min(stage.width, stage.height*1.25)
            assert abs((max(occupied)-min(occupied)+1)-expected_w) < 10, (name, size, expected_w, occupied[0], occupied[-1])
            expected_left = (stage.width-expected_w)/2
            assert abs(min(occupied)-expected_left) < 6, "Video is not centered"
            if expected_left > 12:
                # Emulator density overrides can leave system status icons over the upper surface edge.
                margin = stage.crop((2, round(48*dpi/160), round(expected_left)-3, stage.height-5))
                assert max(ImageStat.Stat(margin).stddev) < .1, ("Wide-mode video leaked into side margins",ImageStat.Stat(margin).stddev,(x1,y1,x2,y2))
            image.save(out/f"{size}-{name}.png")
            records.append({"screen":size,"dpi":dpi,"view":name,"stage":[stage.width,stage.height],
                            "visible_band_width":max(occupied)-min(occupied)+1,"expected_fit_width":expected_w})
            print("PASS:", size, name, flush=True)
        click(desc="校正参数")
        assert not any(n.get("content-desc")=="校正画面铺满横屏" for n in nodes()), "Legacy fill control remains"
        click(text="完成")
finally:
    adb("shell", "wm", "size", "1920x1200"); adb("shell", "wm", "density", "240")
result = {"passed":True,"checks":records,"limit":"Emulator geometry checks, not physical vehicle-tablet performance."}
(out/"aspect-check.json").write_text(json.dumps(result,indent=2)+"\n",encoding="utf-8")
