"""Bounded device check of the direct decoder correction path, without calibration edits."""
import io,json,re,subprocess,sys,time
import xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image,ImageChops,ImageStat

s=sys.argv[1]; out=Path('verification/sampling'); checks=[]
def adb(*args): return subprocess.check_output(['adb','-s',s,*args],timeout=20)
def nodes():
    adb('shell','uiautomator','dump','/sdcard/leap-preserve.xml')
    ns=list(ET.fromstring(adb('shell','cat','/sdcard/leap-preserve.xml')).iter('node'))
    assert any(n.get('package')=='com.leapvideo.player' for n in ns),'App left foreground'
    return ns
def click(label):
    n=next(n for n in nodes() if label in (n.get('text'),n.get('content-desc')))
    x,y,r,b=map(int,re.findall(r'\d+',n.get('bounds')))
    adb('shell','input','tap',str((x+r)//2),str((y+b)//2)); time.sleep(.3)
def capture(name):
    im=Image.open(io.BytesIO(adb('exec-out','screencap','-p'))).convert('RGB')
    im.save(out/(name+'.png')); return im

ns=nodes()
if any(n.get('content-desc')=='暂停' for n in ns): click('暂停')
click('校正参数')
assert next(n for n in nodes() if n.get('content-desc')=='原始细节优先').get('checked')=='true'
click('完成')
ns=nodes()
if next(n for n in ns if n.get('content-desc')=='鱼眼校正').get('checked')!='true': click('鱼眼校正')
for label in ['放大前方','放大后方','放大左侧','放大右侧','四目总览']:
    click(label)
    im=capture(label+'-direct')
    n=next(n for n in nodes() if n.get('content-desc')=='四目视频画面')
    box=tuple(map(int,re.findall(r'\d+',n.get('bounds'))))
    assert sum(ImageStat.Stat(im.crop(box)).stddev)>30
    checks.append(label)
click('鱼眼校正'); raw=capture('raw-preserve-on')
click('校正参数'); click('原始细节优先'); click('完成')
raw2=capture('raw-preserve-off')
assert ImageChops.difference(raw.crop(box),raw2.crop(box)).getbbox() is None,'Raw video changed'
click('校正参数'); click('原始细节优先'); click('完成'); click('鱼眼校正')
capture('final-direct')
(out/'phone-check.json').write_text(json.dumps({'passed':True,'views':checks,'raw_pixels_identical':True,
    'limit':'Functional display checks; not a measured resolution improvement.'},ensure_ascii=False,indent=2),encoding='utf-8')
print('PASS: five views, default setting, raw pixel equality')
