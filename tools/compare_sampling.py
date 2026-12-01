"""Isolate pre-AI downsampling loss on the same source frame, projection and output size.

This CPU reconstruction is a diagnostic, not an Android GPU screenshot or AI output.
"""
from pathlib import Path
import json
import cv2
import numpy as np
from PIL import Image, ImageDraw

out=Path('verification/sampling'); out.mkdir(parents=True,exist_ok=True)
source=cv2.imread('source-frame.png')[768:1536,960:1920]

def project(w,h):
    u=(np.arange(w,dtype=np.float32)+.5)/w*2-1
    v=(1-(np.arange(h,dtype=np.float32)+.5)/h*2)/(w/h)
    x,y=np.meshgrid(u,v)
    k=.45
    half=np.deg2rad(60)
    scale=(k+1)*np.sin(half)/(k+np.cos(half))
    x*=scale; y*=scale
    t=(k*(k+1)+np.sqrt((k+1)**2+x*x*(1-k*k)))/(x*x+(k+1)**2)
    dx,dy,dz=t*x,t*y,t*(k+1)-k
    rho=np.hypot(dx,dy)
    theta=np.arctan2(rho,dz)
    radial=np.divide(theta,np.deg2rad(100)*rho,out=np.full_like(rho,1/np.deg2rad(100)),where=rho>1e-8)
    mx=(.5+.5*radial*dx)*960-.5
    my=(.5-.625*radial*dy)*768-.5
    return cv2.remap(source,mx,my,cv2.INTER_CUBIC,borderMode=cv2.BORDER_REPLICATE)

direct=project(1440,1152)
# This is the input loss before neural inference. The model cannot directly access discarded samples.
small=project(360,288)
resized=cv2.resize(small,(1440,1152),interpolation=cv2.INTER_CUBIC)
box=(330,220,1100,650)
x1,y1,x2,y2=box
a,b=resized[y1:y2,x1:x2],direct[y1:y2,x1:x2]
pair=Image.new('RGB',((x2-x1)*2,y2-y1+32),(20,20,20))
draw=ImageDraw.Draw(pair)
draw.text((8,8),'360px projection -> 1440px (pre-AI sampling loss)',fill='white')
draw.text((x2-x1+8,8),'Direct source -> 1440px projection',fill='white')
pair.paste(Image.fromarray(cv2.cvtColor(a,cv2.COLOR_BGR2RGB)),(0,32))
pair.paste(Image.fromarray(cv2.cvtColor(b,cv2.COLOR_BGR2RGB)),(x2-x1,32))
pair.save(out/'sampling-comparison.png')
cv2.imwrite(str(out/'direct.png'),direct)
cv2.imwrite(str(out/'small-upscaled.png'),resized)
(out/'diagnostic.json').write_text(json.dumps({'input_tile':[960,768], 'output':[1440,1152],
    'pre_ai_input':[360,288], 'projection':'Panini 0.45, horizontal FOV 120, zero viewing rotation',
    'crop':box,'mean_absolute_difference':float(np.abs(a.astype(float)-b).mean()),
    'limit':'CPU interpolation experiment isolates resizing. Does not establish GPU parity, lens calibration, or a quality score.'},indent=2))
print(out/'sampling-comparison.png')
