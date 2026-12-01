"""Capture legacy/current framing and compare the raw playback path with a source frame."""
import io
import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image, ImageChops, ImageStat

serial,phase,folder=sys.argv[1:4]
out=Path(folder); out.mkdir(parents=True,exist_ok=True)

def adb(*args,binary=False):
    result=subprocess.run(["adb","-s",serial,*args],capture_output=True,check=True)
    return result.stdout if binary else result.stdout.decode("utf-8",errors="replace")

def nodes():
    adb("shell","uiautomator","dump","/sdcard/leap-framing.xml")
    return list(ET.fromstring(adb("shell","cat","/sdcard/leap-framing.xml")).iter("node"))

def find(desc=None,text=None):
    return next(n for n in nodes() if (desc is None or n.get("content-desc")==desc) and (text is None or n.get("text")==text))

def bounds(node): return [int(v) for v in re.findall(r"\d+",node.get("bounds"))]

def tap(x,y):
    adb("shell","input","tap",str(round(x)),str(round(y)));time.sleep(.6)

def click(desc=None,text=None):
    x1,y1,x2,y2=bounds(find(desc,text));tap((x1+x2)/2,(y1+y2)/2)

def switch(desc,enabled):
    node=find(desc=desc)
    if (node.get("checked")=="true")!=enabled:
        x1,y1,x2,y2=bounds(node);tap((x1+x2)/2,(y1+y2)/2)

def shot(name):
    im=Image.open(io.BytesIO(adb("exec-out","screencap","-p",binary=True))).convert("RGB")
    im.save(out/f"device-{name}.png");return im

adb("shell","am","force-stop","com.leapvideo.player")
adb("shell","am","start","-n","com.leapvideo.player/.MainActivity","-a","android.intent.action.MAIN")
time.sleep(2)
size=[int(v) for v in re.findall(r"\d+",adb("shell","wm","size"))][-2:]
density=int(re.findall(r"\d+",adb("shell","wm","density"))[-1])/160
tap(26*density,size[1]-26*density)
assert find(desc="播放").get("enabled")=="true"
click(desc="放大前方")
switch("鱼眼校正",True)
seek=next(n for n in nodes() if n.get("class")=="android.widget.SeekBar")
x1,y1,x2,y2=bounds(seek);tap(x1+16*density,(y1+y2)/2)
assert find(text="00:00") is not None

if phase=="before":
    click(desc="校正参数");click(text="重置此镜头");click(text="完成")
    shot("legacy-105-fill")
    (out/"before.json").write_text(json.dumps({"phase":phase,"view_fov":105,"source_scanline_span_px":960*105/200})+"\n",encoding="utf-8")
    print("PASS: captured 1.0.1 legacy 105-degree full-width view at 00:00",flush=True)
else:
    click(desc="校正参数")
    assert find(desc="校正画面铺满横屏").get("checked")=="false"
    click(text="还原取景")
    assert any(re.sub(r"\s+"," ",n.get("text","")).startswith("显示视场角 120.0") for n in nodes())
    click(text="完成")
    corrected=shot("fit-120")
    region=bounds(find(desc="四目视频画面"));x1,y1,x2,y2=region
    w=min(x2-x1,(y2-y1)*1.25);h=w/1.25
    left=round(x1+(x2-x1-w)/2+1);top=round(y1+(y2-y1-h)/2+1)
    right=round(x1+(x2-x1+w)/2-1);bottom=round(y1+(y2-y1+h)/2-1)
    margin=corrected.crop((x1+5,y1+30,left-5,y2-30))
    assert max(ImageStat.Stat(margin).stddev)<.1,"Fit mode did not leave expected side margins"
    click(desc="校正参数");switch("校正画面铺满横屏",True);click(text="完成")
    filled=shot("optional-fill-120")
    assert sum(ImageStat.Stat(filled.crop((x1+5,y1+30,left-5,y2-30))).stddev)>30
    click(desc="校正参数");switch("校正画面铺满横屏",False);click(text="完成")
    switch("鱼眼校正",False)
    click(desc="校正参数");switch("单目高清采样",False);click(text="完成")
    raw_before=shot("raw-unfiltered").crop((left,top,right,bottom))
    click(desc="校正参数");switch("单目高清采样",True);click(text="完成")
    raw_after=shot("raw-enhancement-bypassed").crop((left,top,right,bottom))
    assert ImageChops.difference(raw_before,raw_after).getbbox() is None,"Raw mode was altered by enhancement"
    reference=Image.open("source-frame.png").convert("RGB").crop((0,0,960,768)).resize(raw_after.size,Image.Resampling.BILINEAR)
    # Exclude the direction badge and outermost rasterization boundary from the reference comparison.
    crop=(8,60,raw_after.width-8,raw_after.height-8)
    a=reference.crop(crop).convert("L");b=raw_after.crop(crop).convert("L")
    error=ImageStat.Stat(ImageChops.difference(a,b)).mean[0]
    def gradient(im):
        horizontal=ImageChops.difference(im.crop((1,0,im.width,im.height)),im.crop((0,0,im.width-1,im.height)))
        vertical=ImageChops.difference(im.crop((0,1,im.width,im.height)),im.crop((0,0,im.width,im.height-1)))
        return (ImageStat.Stat(horizontal).mean[0]+ImageStat.Stat(vertical).mean[0])/2
    ratio=gradient(b)/gradient(a)
    assert error<15,("Source reference mismatch",error)
    assert .85<ratio<1.3,("Unexpected raw-path edge attenuation",ratio)
    switch("鱼眼校正",True)
    record={"passed":True,"device":serial,"view_fov":120,"source_scanline_span_px":960*120/200,
            "reference_viewport_px":[right-left,bottom-top],"raw_bypasses_enhancement":True,
            "raw_source_luma_mean_absolute_error":error,"raw_to_source_gradient_ratio":ratio,
            "note":"Source/render comparison uses equal-sized raw frames. Framing changes reduce enlargement; they do not recover missing detail."}
    (out/"display-check.json").write_text(json.dumps(record,indent=2)+"\n",encoding="utf-8")
    print(json.dumps(record,indent=2),flush=True)
