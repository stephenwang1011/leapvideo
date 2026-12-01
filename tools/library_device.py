"""Small UI/fixture helper for the dedicated recording-library emulator."""
import io
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image

ADB = r"D:\young\work\hackapp\android-sdk\platform-tools\adb.exe"
SERIAL = "emulator-5580"
OUT = Path("verification/library")
OUT.mkdir(parents=True, exist_ok=True)

def adb(*args):
    return subprocess.run([ADB, "-s", SERIAL, *args], capture_output=True, check=True).stdout

def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/library-ui.xml")
    raw = adb("shell", "cat", "/sdcard/library-ui.xml")
    return list(ET.fromstring(raw).iter("node"))

def click(label):
    for node in nodes():
        if label in (node.get("text"), node.get("content-desc"), node.get("resource-id")):
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
            adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))
            time.sleep(.7)
            return
    raise AssertionError("Missing " + label)

def snapshot(name):
    Image.open(io.BytesIO(adb("exec-out", "screencap", "-p"))).save(OUT / (name + ".png"))
    values = nodes()
    for n in values:
        if n.get("text") or n.get("content-desc"):
            print(n.get("text"), "|", n.get("content-desc"), "|", n.get("resource-id"), n.get("bounds"))
    (OUT / (name + ".xml")).write_text(ET.tostring(ET.fromstring(adb("shell", "cat", "/sdcard/library-ui.xml")), encoding="unicode"), encoding="utf-8")

if __name__ == "__main__":
    action, *args = sys.argv[1:]
    if action == "setup":
        paths = ["driverecord/2026-11-30_120000.mp4", "driverecord/2026-11-29_090000.mp4",
                 "driverecord/2026-11-28/clip.mp4", "sentinel/2026-11-30_140000.mp4",
                 "sentinel/2026-11-27_080000.mp4", "music/2026-11-30_180000.mp4"]
        for path in paths:
            target = "/sdcard/Download/LeapLibrary/" + path
            adb("shell", "mkdir", "-p", str(Path(target).parent).replace("\\", "/"))
            adb("push", ".local/library-fixture.mp4", target)
        adb("shell", "touch", "/sdcard/Download/LeapLibrary/driverecord/empty.h264")
        adb("push", ".local/library-fixture.mp4", "/sdcard/Download/LeapLibrary/sentinel/thumbnail.jpg")
    elif action == "click":
        for label in args:
            click(label)
    elif action == "snapshot":
        snapshot(args[0])
