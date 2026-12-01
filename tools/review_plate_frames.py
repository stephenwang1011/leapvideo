"""Extract source frames for selecting a plate-recovery interval; no generated detail."""
import sys
from pathlib import Path
import av
from PIL import Image, ImageDraw

source=Path(sys.argv[1])
out=Path(sys.argv[2])
out.mkdir(parents=True,exist_ok=True)
times=[0,5,10,20,35,60,90,120,150,170]
sheet=Image.new("RGB",(1280,5*536),(22,24,27))
draw=ImageDraw.Draw(sheet)
with av.open(str(source)) as container:
    stream=container.streams.video[0]
    for index,seconds in enumerate(times):
        container.seek(int(seconds/stream.time_base),stream=stream,backward=True)
        for frame in container.decode(stream):
            if frame.time is not None and frame.time+0.001>=seconds:
                image=frame.to_image()
                image.save(out/f"source-{seconds:03d}s.png")
                preview=image.resize((640,512),Image.Resampling.LANCZOS)
                x=index%2*640; y=index//2*536
                sheet.paste(preview,(x,y+24))
                draw.text((x+8,y+5),f"SOURCE {seconds:03d} sec | 1920x1536",fill="white")
                break
sheet.save(out/"source-contact.png")
print(out/"source-contact.png")
