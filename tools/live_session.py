"""Sets up an emulator with a mock Immich server, then waits for one action at a time from a person. It never taps by itself.

Other end: the `emu` tool. Every action is answered with a picture and the list of what is on the screen.

Phone:  Pictures/Trips (shared, phone1), Pictures/WhatsApp Images (wa1), DCIM/Camera (cam1)
Immich: Trips (shared, cloud1), Cloud Only (cloud2), Camera (cloud3); four people
Good result: Trips once with 3 photos, WhatsApp Images, Cloud Only, "Camera (cloud)" on the first page.
"""
import io, json, os, re, shlex, subprocess, sys, threading, time, urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from PIL import Image, ImageDraw

PKG = "com.immichpicker.app"
OUT = "picker-test"
os.makedirs(OUT, exist_ok=True)


def picture(label, color):
    image = Image.new("RGB", (900, 900), color)
    ImageDraw.Draw(image).text((60, 380), label, fill="white", font_size=130)
    data = io.BytesIO()
    image.save(data, "JPEG")
    return data.getvalue()


COLORS = {"shared": "purple", "phone1": "green", "wa1": "teal", "cam1": "olive",
          "cloud1": "navy", "cloud2": "maroon", "cloud3": "brown"}
PHOTOS = {name: picture(name, color) for name, color in COLORS.items()}
CLOUD = {"shared": 1, "cloud1": 2, "cloud2": 3, "cloud3": 4}
UUID = {name: f"00000000-0000-4000-8000-00000000000{n}" for name, n in CLOUD.items()}
BY_ID = {uuid: name for name, uuid in UUID.items()}
ALBUMS = {"a1": ("Trips", ["shared", "cloud1"]), "a2": ("Cloud Only", ["cloud2"]), "a3": ("Camera", ["cloud3"])}


def asset(name):
    return {"id": UUID[name], "type": "IMAGE", "originalMimeType": "image/jpeg", "originalFileName": f"{name}.jpg",
            "fileCreatedAt": f"2026-12-1{CLOUD[name]}T10:00:00.000Z", "width": 900, "height": 900,
            "isFavorite": False, "exifInfo": {"fileSizeInByte": len(PHOTOS[name])}}


class Immich(BaseHTTPRequestHandler):
    def reply(self, body, kind="application/json", code=200):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def handle_any(self):
        size = int(self.headers.get("Content-Length") or 0)
        body = json.loads(self.rfile.read(size) or b"{}") if size else {}
        path = self.path.split("?")[0].removeprefix("/api/")
        if path == "server/version":
            return self.reply({"major": 3, "minor": 4, "patch": 2})
        if path == "users/me":
            return self.reply({"id": "u1", "name": "Tester", "email": "t@example.com"})
        if path == "albums":
            return self.reply([{"id": i, "albumName": n, "assetCount": len(p), "albumThumbnailAssetId": UUID[p[-1]],
                                "updatedAt": "2026-12-15T10:00:00.000Z"} for i, (n, p) in ALBUMS.items()])
        if path == "search/person":
            return self.reply([])
        if path == "people":
            return self.reply({"people": [{"id": f"p{i}", "name": f"Person {i}"} for i in range(1, 5)]})
        if path == "search/metadata":
            names = ALBUMS[body["albumIds"][0]][1] if body.get("albumIds") else list(CLOUD)
            if body.get("trashedAfter") or body.get("page", 1) > 1:
                names = []
            return self.reply({"assets": {"items": [asset(n) for n in names], "nextPage": None}})
        match = re.fullmatch(r"assets/([^/]+)(/thumbnail|/original)?", path)
        if match and match[1] in BY_ID:
            name = BY_ID[match[1]]
            return self.reply(PHOTOS[name], "image/jpeg") if match[2] else self.reply(asset(name))
        if re.fullmatch(r"people/p\d/thumbnail", path):
            return self.reply(picture(path[7:9], "orange"), "image/jpeg")
        self.reply({"message": "not found"}, code=404)

    do_GET = do_POST = handle_any

    def log_message(self, *args):
        with open(f"{OUT}/server.log", "a") as log:
            log.write(self.command + " " + self.path + "\n")


def adb(*args, check=False):
    result = subprocess.run(["adb", *args], capture_output=True, text=True)
    if check and result.returncode:
        raise SystemExit(f"adb {args}: {result.stdout}{result.stderr}")
    return result.stdout


BOX = os.environ["LIVE_BOX"]


def upload(path, name):
    subprocess.run(["curl", "-sf", "-m", "30", "-o", "/dev/null", "-F", f"file=@{path};filename={name}", f"{BOX}/vol-upload/upload"])


def command():
    """The one pending action as (number, adb arguments)."""
    try:
        with urllib.request.urlopen(f"{BOX}/trackers/static/emucmd.txt?t={time.time()}", timeout=10) as r:
            number, _, rest = r.read().decode().strip().partition(" ")
            return int(number), shlex.split(rest)
    except (OSError, ValueError):
        return 0, []


def answer(number, text):
    adb("wait-for-device")
    time.sleep(1.5)
    with open("s.png", "wb") as image:
        image.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
    for _ in range(4):
        adb("shell", "rm", "-f", "/sdcard/s.xml")  # a failed dump must never show the previous screen
        adb("shell", "uiautomator", "dump", "/sdcard/s.xml")
        xml = adb("exec-out", "cat", "/sdcard/s.xml")
        if "<node" in xml:
            break
        time.sleep(1)
    for name, body in (("s.xml", xml), ("s.txt", text)):
        with open(name, "w") as f:
            f.write(body)
    for ext in ("png", "xml", "txt"):  # txt last: it tells the other end that the answer is complete
        upload(f"s.{ext}", f"emulive-{number}.{ext}")
    os.makedirs("live-out", exist_ok=True)
    os.replace("s.png", f"live-out/{number}.png")
    os.replace("s.xml", f"live-out/{number}.xml")


def main():
    last = command()[0]  # ignore anything left over from an earlier session
    server = ThreadingHTTPServer(("0.0.0.0", 2283), Immich)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("wait-for-device")
    # "Boot completed" comes seconds before shared storage accepts files (run 51734494443), so try a real one.
    for _ in range(120):
        if "ok" in adb("shell", "mkdir -p /sdcard/Pictures && touch /sdcard/Pictures/ready.tmp && rm /sdcard/Pictures/ready.tmp && echo ok"):
            break
        time.sleep(1)
    else:
        raise SystemExit("shared storage never accepted a file")
    for name, folder in {"shared": "Pictures/Trips", "phone1": "Pictures/Trips", "wa1": "Pictures/WhatsApp Images",
                         "cam1": "DCIM/Camera"}.items():
        with open(f"{name}.jpg", "wb") as image:
            image.write(PHOTOS[name])
        adb("shell", f"mkdir -p '/sdcard/{folder}'")
        adb("push", f"{name}.jpg", f"/sdcard/{folder}/{name}.jpg", check=True)
    adb("shell", "content call --uri content://media --method scan_volume --arg external_primary")
    for apk in sys.argv[1:]:
        adb("install", "-r", apk, check=True)
    # Like the phone: some other app is on Android's allowed list, this one is not.
    for namespace in ("mediaprovider", "storage_native_boot"):
        adb("shell", "device_config", "override", namespace, "allowed_cloud_providers", "com.example.other")
    print("READY, waiting for actions", flush=True)
    with open("ready.txt", "w") as f:
        f.write(f"baseline {last}\n")
    upload("ready.txt", "emulive-ready.txt")
    heard = time.time()
    while time.time() - heard < 900:
        number, args = command()
        if number <= last:
            time.sleep(1)
            continue
        last, heard = number, time.time()
        print(f"{time.strftime('%T')} adb {' '.join(args)}", flush=True)
        if args == ["quit"]:
            answer(number, "bye")
            break
        done = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=120)
        answer(number, (done.stdout + done.stderr)[-20000:])


try:
    main()
finally:
    with open(f"{OUT}/logcat.txt", "w") as log:
        log.write(adb("logcat", "-d"))
