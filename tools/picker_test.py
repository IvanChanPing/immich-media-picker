"""Tests the owner build on an emulator: a mock Immich server here, every tap done by Maestro.

Phone:  Pictures/Trips (shared, phone1), Pictures/WhatsApp Images (wa1), DCIM/Camera (cam1)
Immich: Trips (shared, cloud1), Cloud Only (cloud2), Camera (cloud3); four people
Expect: Trips once with 3 photos, WhatsApp Images, Cloud Only, "Camera (cloud)" on the first page.
"""
import io, json, os, re, subprocess, sys, threading, time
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


def maestro(flow):
    print(f"--- {flow}", flush=True)
    done = subprocess.run(["maestro", "test", "--test-output-dir", OUT, f"tools/maestro/{flow}.yaml"])
    if done.returncode:
        with open(f"{OUT}/failed-{flow}.png", "wb") as image:
            image.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
        raise SystemExit(f"FAIL: {flow}")


def main():
    server = ThreadingHTTPServer(("0.0.0.0", 2283), Immich)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("wait-for-device")
    for name, folder in {"shared": "Pictures/Trips", "phone1": "Pictures/Trips", "wa1": "Pictures/WhatsApp Images",
                         "cam1": "DCIM/Camera"}.items():
        with open(f"{name}.jpg", "wb") as image:
            image.write(PHOTOS[name])
        adb("shell", f"mkdir -p '/sdcard/{folder}'")
        adb("push", f"{name}.jpg", f"/sdcard/{folder}/{name}.jpg", check=True)
    adb("shell", "content call --uri content://media --method scan_volume --arg external_primary")
    adb("install", "-r", sys.argv[1], check=True)
    for permission in ("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO"):
        adb("shell", "pm", "grant", PKG, "android.permission." + permission)

    # 1. The access button, through the real Shizuku started the way its release notes say.
    adb("install", "-r", sys.argv[2], check=True)
    adb("shell", "monkey -p moe.shizuku.privileged.api -c android.intent.category.LAUNCHER 1")
    print(adb("shell", "pm_path=$(pm path moe.shizuku.privileged.api) && apk_path=${pm_path#package:} "
                       "&& $(dirname $apk_path)/lib/*/libshizuku.so"))
    before = adb("shell", "device_config get mediaprovider allowed_cloud_providers").strip()
    print("allowed before:", before)
    if PKG in before:
        raise SystemExit("FAIL: already allowed, the button would prove nothing")
    maestro("1-access")
    for namespace in ("mediaprovider", "storage_native_boot"):
        for key, wanted in (("allowed_cloud_providers", PKG), ("cloud_media_feature_enabled", "true")):
            got = adb("shell", "device_config", "get", namespace, key).strip()
            print(f"{namespace}/{key} = {got}")
            if got != wanted:
                raise SystemExit(f"FAIL: {namespace}/{key} is {got}, not {wanted}")

    # 2. Sign in, then make it the current provider.
    maestro("2-connect")
    adb("root")
    adb("wait-for-device")
    print(adb("shell", f"content read --uri 'content://media/cli?cmd=set-cloud-provider+{PKG}.cloudmedia'"),
          adb("shell", "content read --uri 'content://media/cli?cmd=get-cloud-provider'"))

    # 3. Albums in Android's own picker, from a cold provider process.
    adb("shell", "am", "force-stop", PKG)
    pickers = [line.strip() for line in adb(
        "shell", "cmd package query-activities --brief -a android.provider.action.PICK_IMAGES -t 'image/*'"
    ).splitlines() if "/" in line and PKG not in line]
    print("pickers:", pickers)
    adb("shell", "am", "start", "-W", "-a", "android.provider.action.PICK_IMAGES", "-t", "'image/*'",
        "-n", next(p for p in pickers if "photopicker" in p.lower() or "providers.media" in p))
    maestro("3-albums")
    print("RESULT: all checks passed")


try:
    main()
finally:
    with open(f"{OUT}/logcat.txt", "w") as log:
        log.write(adb("logcat", "-d"))
