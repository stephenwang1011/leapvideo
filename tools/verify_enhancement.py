"""Check the on-device shader on the same paused frame, controls, and saved state."""
import io
import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image, ImageChops, ImageStat

serial=sys.argv[1]
out=Path(sys.argv[2]); out.mkdir(parents=True,exist_ok=True)

def adb(*args,binary=False):
    value=subprocess.run(["adb","-s",serial,*args],capture_output=True,check=True).stdout
    return value if binary else value.decode("utf-8",errors="replace")

def nodes():
    adb("shell","uiautomator","dump","/sdcard/leap-enhance.xml")
    return list(ET.fromstring(adb("shell","cat","/sdcard/leap-enhance.xml")).iter("node"))

def find(desc=None,text=None):
    return next(n for n in nodes() if (desc is None or n.get("content-desc")==desc) and (text is None or n.get("text")==text))

def rect(node): return [int(v) for v in re.findall(r"\d+",node.get("bounds"))]

def tap(x,y):
    adb("shell","input","tap",str(round(x)),str(round(y)))
    time.sleep(.55)

def click(desc=None,text=None):
    x1,y1,x2,y2=rect(find(desc,text)); tap((x1+x2)/2,(y1+y2)/2)

def set_mode(enabled):
    click(desc="校正参数")
    switch=find(desc="单目高清采样")
    if (switch.get("checked")=="true")!=enabled:
        x1,y1,x2,y2=rect(switch);tap((x1+x2)/2,(y1+y2)/2)
    assert (find(desc="细节增强").get("enabled")=="true")==enabled
    click(text="完成")

def capture(name,region):
    im=Image.open(io.BytesIO(adb("exec-out","screencap","-p",binary=True))).convert("RGB")
    im.save(out/f"device-{name}.png")
    return im.crop(region)

adb("shell","am","force-stop","com.leapvideo.player")
adb("shell","am","start","-n","com.leapvideo.player/.MainActivity","-a","android.intent.action.MAIN")
time.sleep(2)
size=[int(v) for v in re.findall(r"\d+",adb("shell","wm","size"))][-2:]
density=int(re.findall(r"\d+",adb("shell","wm","density"))[-1])/160
pause=next((n for n in nodes() if n.get("content-desc")=="暂停"),None)
if pause is not None:
    x1,y1,x2,y2=rect(pause);tap((x1+x2)/2,(y1+y2)/2)
assert find(desc="播放").get("enabled")=="true"
results=[]
for index,name in enumerate(["前方","后方","左侧","右侧"]):
    click(desc="放大"+name)
    assert find(desc="放大"+name).get("selected")=="true"
    region=rect(find(desc="四目视频画面"))
    set_mode(False); before=capture(f"lens-{index+1}-linear",region)
    set_mode(True); after=capture(f"lens-{index+1}-enhanced",region)
    delta=ImageStat.Stat(ImageChops.difference(before,after)).mean
    assert .05<sum(delta)/3<12,delta
    assert sum(ImageStat.Stat(after).stddev)>60
    results.append({"direction":name,"mean_absolute_rgb_delta":delta,"rendered":True})
    print(f"PASS: lens {index+1} enhancement changes the same paused frame; delta {delta}",flush=True)

click(desc="校正参数")
strength=find(desc="细节增强"); x1,y1,x2,y2=rect(strength)
tap((x1+x2)/2,(y1+y2)/2)
click(text="完成")
set_mode(False)
adb("shell","am","force-stop","com.leapvideo.player")
adb("shell","am","start","-n","com.leapvideo.player/.MainActivity","-a","android.intent.action.MAIN")
time.sleep(2)
pause=next((n for n in nodes() if n.get("content-desc")=="暂停"),None)
if pause is not None:
    x1,y1,x2,y2=rect(pause);tap((x1+x2)/2,(y1+y2)/2)
click(desc="校正参数")
assert find(desc="单目高清采样").get("checked")=="false"
assert any(re.sub(r"\s+"," ",n.get("text","")).startswith("细节增强 50.0") for n in nodes())
click(text="完成")
set_mode(True)
click(desc="四目总览")
record={"passed":True,"device":serial,"comparisons":results,"settings_persist":True,
        "note":"A nonzero delta confirms rendering changes, not recovery of missing source detail."}
(out/"enhancement-render.json").write_text(json.dumps(record,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")
print(json.dumps(record,ensure_ascii=False,indent=2))
