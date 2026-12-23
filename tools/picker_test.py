"""Drives Android's real photo picker with this app as cloud provider and a mock Immich server.

Phone:  Pictures/Trips (shared, phone1), Pictures/WhatsApp Images (wa1), DCIM/Camera (cam1)
Immich: Trips (shared, cloud1), Cloud Only (cloud2), Camera (cloud3); four people
Expect: Trips once with 3 photos, WhatsApp Images, Cloud Only, "Camera (cloud)" on the first page.
"""
import io, json, os, re, subprocess, sys, threading, time
import xml.etree.ElementTree as ET
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from PIL import Image, ImageDraw

PKG = "io.github.immichmediapicker"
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


def nodes():
    for _ in range(5):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        text = adb("exec-out", "cat", "/sdcard/ui.xml")
        try:
            return [n.attrib for n in ET.fromstring(text).iter("node")]
        except ET.ParseError:
            time.sleep(1)
    return []


def labels(items):
    return [value for n in items for value in (n.get("text"), n.get("content-desc")) if value]


def shot(name):
    data = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout
    with open(f"{OUT}/{name}.png", "wb") as image:
        image.write(data)
    seen = labels(nodes())
    with open(f"{OUT}/{name}.txt", "w") as text:
        text.write("\n".join(seen))
    print(f"--- {name}: {seen}", flush=True)
    return seen


def center(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node["bounds"]))
    return str((x1 + x2) // 2), str((y1 + y2) // 2)


def tap(test, what, seconds=40):
    deadline = time.time() + seconds
    while time.time() < deadline:
        found = [n for n in nodes() if test(n)]
        if found:
            adb("shell", "input", "tap", *center(found[0]))
            return
        time.sleep(1)
    shot("missing-" + re.sub(r"\W+", "-", what))
    raise SystemExit(f"FAIL: never saw {what}")


def text_is(*names):
    return lambda n: n.get("text") in names or n.get("content-desc") in names


def by_id(name):
    return lambda n: n.get("resource-id", "").endswith("/" + name)


def main():
    server = ThreadingHTTPServer(("0.0.0.0", 2283), Immich)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("root")
    adb("wait-for-device")
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    for name, folder in {"shared": "Pictures/Trips", "phone1": "Pictures/Trips", "wa1": "Pictures/WhatsApp Images",
                         "cam1": "DCIM/Camera"}.items():
        with open(f"{name}.jpg", "wb") as image:
            image.write(PHOTOS[name])
        adb("shell", f"mkdir -p '/sdcard/{folder}'")
        adb("push", f"{name}.jpg", f"/sdcard/{folder}/{name}.jpg", check=True)
    adb("shell", "content call --uri content://media --method scan_volume --arg external_primary")
    print(adb("shell", "content query --uri content://media/external/images/media "
                       "--projection _id:_display_name:relative_path"))
    adb("install", "-r", sys.argv[1], check=True)
    for permission in ("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO"):
        adb("shell", "pm", "grant", PKG, "android.permission." + permission)
    for namespace in ("mediaprovider", "storage_native_boot"):
        adb("shell", "device_config", "override", namespace, "allowed_cloud_providers", PKG)
        adb("shell", "device_config", "override", namespace, "cloud_media_feature_enabled", "true")
    print("picker module:", adb("shell", "pm list packages --show-versioncode | grep -E 'media.module|photopicker'"))
    adb("logcat", "-c")

    adb("shell", "am", "start", "-W", "-n", f"{PKG}/.ui.SetupActivity")
    for field, value in (("serverUrl", "http://10.0.2.2:2283"), ("apiKey", "testkey")):
        tap(by_id(field), field)
        adb("shell", "input", "text", value)
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(1)
    tap(by_id("connectButton"), "connectButton")
    time.sleep(4)
    print("provider:", adb("shell", f"content read --uri 'content://media/cli?cmd=set-cloud-provider+{PKG}.cloudmedia'"),
          adb("shell", "content read --uri 'content://media/cli?cmd=get-cloud-provider'"))
    shot("1-connected")

    adb("shell", "am", "force-stop", PKG)  # albums must work from a cold provider process
    adb("shell", "am", "start", "-W", "-a", "android.provider.action.PICK_IMAGES", "-t", "'image/*'")
    time.sleep(8)
    shot("2-photos")
    tap(text_is("Collections", "Albums"), "Collections tab")
    time.sleep(6)
    seen = list(shot("3-collections"))
    most_trips = seen.count("Trips")
    for page in range(4):
        adb("shell", "input", "swipe", "540", "1900", "540", "900", "600")
        time.sleep(2)
        now = shot(f"3-collections-{page + 2}")
        most_trips = max(most_trips, now.count("Trips"))
        seen += now
    problems = [f"album missing: {name}" for name in ("Trips", "WhatsApp Images", "Cloud Only", "Camera (cloud)")
                if name not in seen]
    if most_trips > 1:
        problems.append("Trips listed more than once")

    for name, expected in (("Trips", 3), ("WhatsApp Images", 1), ("Cloud Only", 1)):
        if name not in seen:
            continue
        for _ in range(8):
            if name in labels(nodes()):
                break
            adb("shell", "input", "swipe", "540", "1100", "540", "1700", "600")
            time.sleep(1)
        tap(text_is(name), name)
        time.sleep(6)
        photos = [value for value in shot("4-" + name.replace(" ", "-")) if "taken on" in value.lower()]
        print(f"{name}: {len(photos)} photos, expected {expected}")
        if len(photos) != expected:
            problems.append(f"{name}: {len(photos)} photos instead of {expected}")
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(3)
    print("RESULT:", problems or "all checks passed")
    return problems


try:
    failed = main()
finally:
    with open(f"{OUT}/logcat.txt", "w") as log:
        log.write(adb("logcat", "-d"))
sys.exit(1 if failed else 0)
