"""Opens one web-based Android emulator in real Chrome and waits for one action at a time from a person.
It never clicks by itself. Other end: tools/webemu. Usage: web_live.py CHANNEL URL"""
import os, shlex, subprocess, sys, time, urllib.request
from PIL import ImageGrab
from playwright.sync_api import sync_playwright

CH, URL = sys.argv[1:3]
BOX = os.environ["LIVE_BOX"]
SEL = "button, a[href], input, select, textarea, [role=button], [role=tab], [role=switch], summary, canvas, iframe"
os.makedirs("out", exist_ok=True)
log = []


def sh(cmd, t=90):
    try:
        r = subprocess.run(cmd, shell=True, capture_output=True, text=True, timeout=t)
        return (r.stdout + r.stderr)[-6000:]
    except subprocess.TimeoutExpired:
        return "TIMEOUT"


def upload(path, name):
    subprocess.run(["curl", "-sf", "-m", "60", "-o", "/dev/null", "-F", f"file=@{path};filename={name}", f"{BOX}/vol-upload/upload"])


def command():
    try:
        with urllib.request.urlopen(f"{BOX}/trackers/static/webemu-{CH}.txt?t={time.time()}", timeout=10) as r:
            n, _, rest = r.read().decode().strip().partition(" ")
            return int(n), shlex.split(rest)
    except (OSError, ValueError):
        return 0, []


def memory():
    kb = sum(int(x) for x in sh("ps -eo rss,args | grep '[c]hrome' | awk '{print $1}'").split() if x.isdigit())
    return f"chrome processes {kb // 1024} MB (shared parts counted more than once); " + sh("free -m | sed -n 2p").strip()


def screen(page):
    out = [f"url: {page.url}"]
    try:
        out.append("text: " + " | ".join(page.inner_text("body", timeout=8000).split("\n"))[:2500])
        for frame in page.frames[:4]:
            for h in frame.query_selector_all(SEL)[:120]:
                b = h.bounding_box()
                if b and b["width"] > 3 and b["height"] > 3 and h.is_visible():
                    name = h.evaluate("e=>e.tagName+(e.id?'#'+e.id:'')+' '+((e.getAttribute('aria-label')||e.innerText||e.value||e.placeholder||e.title||'')+'').trim().slice(0,60)")
                    out.append(f"  [{int(b['x'] + b['width'] / 2)},{int(b['y'] + b['height'] / 2)} {int(b['width'])}x{int(b['height'])}] {name}")
    except Exception as e:
        out.append(f"page list failed: {str(e)[:200]}")
    return "\n".join(out)


def answer(n, page, text):
    ImageGrab.grab().save("s.png")
    with open("s.txt", "w") as f:
        f.write(f"{text}\n{screen(page)}\nconsole: {log[-6:]}\n{memory()}\n")
    upload("s.png", f"webemu-{CH}-{n}.png")
    upload("s.txt", f"webemu-{CH}-{n}.txt")
    os.replace("s.png", f"out/{n}.png")
    os.replace("s.txt", f"out/{n}.txt")


def act(ctx, page, a):
    k, a = a[0], a[1:]
    m = page.mouse
    if k == "click":
        m.click(float(a[0]), float(a[1]), delay=120)
    elif k == "hold":
        m.click(float(a[0]), float(a[1]), delay=900)
    elif k == "drag":
        x1, y1, x2, y2 = map(float, a[:4])
        m.move(x1, y1); m.down(); m.move(x2, y2, steps=20); m.up()
    elif k == "type":
        page.keyboard.type(a[0], delay=90)
    elif k == "key":
        page.keyboard.press(a[0])
    elif k == "file":  # give FILE to the nth file input
        page.locator("input[type=file]").nth(int(a[1]) if len(a) > 1 else 0).set_input_files(a[0])
    elif k == "pick":  # click X Y opens the file picker, FILE goes in
        with page.expect_file_chooser(timeout=15000) as fc:
            m.click(float(a[0]), float(a[1]))
        fc.value.set_files(a[2])
    elif k == "goto":
        page.goto(a[0], wait_until="domcontentloaded", timeout=80000)
    elif k == "eval":
        return str(page.evaluate(a[0]))[:4000]
    elif k == "sh":
        return sh(a[0])
    elif k == "wait":
        page.wait_for_timeout(float(a[0]) * 1000)
        return "waited"
    elif k != "look":
        return "unknown action " + k
    page.wait_for_timeout(2500)
    return "ok"


last = command()[0]
with sync_playwright() as p:
    ctx = p.chromium.launch_persistent_context(
        "profile", channel="chrome", headless=False, no_viewport=True, accept_downloads=True,
        args=["--window-size=1400,1000", "--window-position=0,0", "--use-angle=swiftshader", "--enable-unsafe-swiftshader", "--ignore-gpu-blocklist"])
    ctx.on("page", lambda pg: pg.on("console", lambda c: log.append(c.text[:200])))
    page = ctx.pages[0]
    page.on("console", lambda c: log.append(c.text[:200]))
    t0 = time.time()
    try:
        page.goto(URL, wait_until="domcontentloaded", timeout=80000)
        first = "opened"
    except Exception as e:
        first = f"open failed: {str(e)[:300]}"
    answer("ready", page, f"{first}; Chrome {ctx.browser.version if ctx.browser else ''}")
    heard = time.time()
    while time.time() - heard < 1200:
        n, a = command()
        if n <= last or not a:
            page.wait_for_timeout(1000)
            continue
        last, heard = n, time.time()
        page = ctx.pages[-1]
        print(time.strftime("%T"), a, flush=True)
        if a[0] == "quit":
            answer(n, page, "bye")
            break
        try:
            r = act(ctx, page, a)
        except Exception as e:
            r = f"ACTION FAILED: {str(e)[:500]}"
        answer(n, ctx.pages[-1], f"{r} [{int(time.time() - t0)} s since the page was opened]")
