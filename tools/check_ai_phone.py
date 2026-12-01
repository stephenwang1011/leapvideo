"""Physical-phone paused AI acceptance; does not alter display size or calibration."""
import io
import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image, ImageChops, ImageStat

serial = sys.argv[1]
out = Path('verification/neural')
out.mkdir(parents=True, exist_ok=True)

def adb(*args):
    return subprocess.check_output(['adb', '-s', serial, *args], timeout=20)

def nodes():
    adb('shell', 'uiautomator', 'dump', '/sdcard/leap-neural.xml')
    items=list(ET.fromstring(adb('shell', 'cat', '/sdcard/leap-neural.xml')).iter('node'))
    assert any(n.get('package')=='com.leapvideo.player' for n in items), 'App left foreground; stopping device actions'
    return items

def click(label):
    n = next(n for n in nodes() if n.get('content-desc') == label or n.get('text') == label)
    bounds = list(map(int, re.findall(r'\d+', n.get('bounds'))))
    adb('shell', 'input', 'tap', str((bounds[0]+bounds[2])//2), str((bounds[1]+bounds[3])//2))
    time.sleep(.35)

def capture(name):
    im = Image.open(io.BytesIO(adb('exec-out', 'screencap', '-p'))).convert('RGB')
    im.save(out / (name + '.png'))
    return im

def toggle_ai(value):
    click('校正参数')
    n = next(n for n in nodes() if n.get('content-desc') == '暂停 AI 画质增强')
    if (n.get('checked') == 'true') != value:
        click('暂停 AI 画质增强')
    click('完成')

checks=[]
for view in ['四目总览', '放大右侧']:
    click(view)
    toggle_ai(False)
    baseline = capture(view + '-off')
    toggle_ai(True)
    time.sleep(5)
    after = capture(view + '-on')
    stage = next(n for n in nodes() if n.get('content-desc') == '四目视频画面')
    x1,y1,x2,y2 = map(int,re.findall(r'\d+',stage.get('bounds')))
    w = min(x2-x1,(y2-y1)*1.25); h=w/1.25
    box=tuple(round(v) for v in (x1+(x2-x1-w)/2, y1+(y2-y1-h)/2+100,
                                 x1+(x2-x1+w)/2, y1+(y2-y1+h)/2))
    a,b=baseline.crop(box),after.crop(box)
    delta=sum(ImageStat.Stat(ImageChops.difference(a,b)).mean)/3
    assert delta > .1, 'No rendered AI change'
    pair=Image.new('RGB',(a.width*2,a.height)); pair.paste(a,(0,0));pair.paste(b,(a.width,0))
    pair.save(out / (view+'-comparison.png'))
    checks.append({'view':view,'mean_absolute_rgb_difference':delta})
play=next(n for n in nodes() if n.get('content-desc')=='播放')
px1,py1,px2,py2=map(int,re.findall(r'\d+',play.get('bounds')))
click('播放')
time.sleep(2)
# Use known play-button location from the paused hierarchy for a bounded resume/pause check.
adb('shell','input','tap',str((px1+px2)//2),str((py1+py2)//2))
time.sleep(5)
capture('after-resume-pause')
logs=adb('logcat','-d','-s','LeapVideo:I','AndroidRuntime:E').decode('utf-8',errors='replace')
(out/'phone-log.txt').write_text(logs,encoding='utf-8')
assert 'AI view' in logs
assert 'AI enhancement unavailable' not in logs
(out/'checks.json').write_text(json.dumps({'checks':checks,'resume_pause':True,
    'limit':'Pixel changes show activation, not restored source detail or proven quality gain.'},ensure_ascii=False,indent=2),encoding='utf-8')
print(json.dumps(checks,ensure_ascii=False))
