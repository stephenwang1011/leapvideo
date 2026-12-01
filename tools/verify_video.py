"""Compare the supplied Annex-B clip with the app's lossless MP4 muxing path."""
import av
import hashlib
import json
import sys
from pathlib import Path


def inspect(path):
    with av.open(path) as container:
        stream = container.streams.video[0]
        metadata = {
            "width": stream.codec_context.width,
            "height": stream.codec_context.height,
            "rate": str(stream.average_rate),
            "duration_seconds": float(stream.duration * stream.time_base) if stream.duration else None,
        }
        digest = hashlib.sha256()
        frames = 0
        for frame in container.decode(stream):
            # Hash decoded YUV pixels in presentation order, excluding allocation padding.
            digest.update(frame.to_ndarray(format="yuv420p").tobytes())
            frames += 1
        metadata.update(frames=frames, decoded_yuv_sha256=digest.hexdigest())
        return metadata


source = inspect(sys.argv[1])
remuxed = inspect(sys.argv[2])
assert source["frames"] == remuxed["frames"] == 4425
assert (source["width"], source["height"]) == (1920, 1536)
assert (remuxed["width"], remuxed["height"]) == (1920, 1536)
assert source["decoded_yuv_sha256"] == remuxed["decoded_yuv_sha256"], "Pixel loss or frame reordering"
assert abs(remuxed["duration_seconds"] - 177) < .001
result = {"passed": True, "source": source, "remuxed": remuxed,
          "conclusion": "All 4425 decoded YUV frames are identical; 1920x1536 retained; duration 177 seconds."}
Path(sys.argv[3]).write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
print(json.dumps(result, indent=2))
