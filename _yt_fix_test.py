import subprocess
import sys
import time
from pathlib import Path

sys.argv = ["quality_check.py", "aff312be"]
sys.path.insert(0, "codec_test")
import quality_check as q  # noqa: E402

ADB = q.ADB
lines = []


def logs(pid, n=40):
    r = subprocess.run(
        [ADB, "-s", "aff312be", "logcat", "-d", "--pid=" + pid, "-t", "600"],
        capture_output=True,
        timeout=120,
    )
    out = (r.stdout or b"").decode("utf-8", "replace")
    sel = [
        ln.strip()[:230]
        for ln in out.splitlines()
        if any(t in ln for t in ("EngineXYT", "EngineXInv", "EngineXNPVid"))
    ]
    return sel[-n:]


q.adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
q.adb("shell", "settings", "put", "system", "user_rotation", "0")
time.sleep(2)
q.adb("shell", "input", "keyevent", "224")
time.sleep(1)
q.adb("shell", "input", "swipe", "720", "2000", "720", "700", "250")
time.sleep(1)
q.adb("shell", "am", "force-stop", "com.subq.enginex")
subprocess.run([ADB, "-s", "aff312be", "logcat", "-c"], capture_output=True, timeout=60)
q.launch()
time.sleep(5)

tab = None
for _ in range(12):
    tab = next(
        (
            x
            for x in q.dump_nodes()
            if x["clickable"] and x["text"].strip().upper().endswith("YOUTUBE")
        ),
        None,
    )
    if tab:
        break
    time.sleep(1)
lines.append(f"tab={tab is not None}")
if tab is not None:
    q.tap_node(tab)
time.sleep(6)

field = q.find_text(q.dump_nodes(), "Поиск на YouTube")
lines.append(f"field={field is not None}")
if field is not None:
    q.tap_node(field)
    time.sleep(1.5)
    q.adb("shell", "input", "text", "Alan%sWalker%sFaded")
    time.sleep(1)
    btn = q.find_text(q.dump_nodes(), "НАЙТИ")
    lines.append(f"find_btn={btn is not None}")
    if btn is not None:
        q.tap_node(btn)
time.sleep(8)
q.adb("shell", "input", "keyevent", "4")  # скрыть клавиатуру
time.sleep(1)
q.shot("yt_fix_search.png")

row = None
for _ in range(8):
    nodes = q.dump_nodes()
    cands = [
        n for n in nodes if n["text"] and "faded" in n["text"].lower() and n["y"] > 900
    ]
    if cands:
        row = cands[0]
        break
    time.sleep(1.5)
lines.append(f"row={row['text'][:60] if row else None!r}")
pid = q.adb("shell", "pidof", "com.subq.enginex").strip()
lines.append(f"pid={pid}")
if row is not None:
    q.tap_node(row)
    time.sleep(14)
q.adb("shell", "input", "tap", "720", "1600")
time.sleep(1)
q.shot("yt_fix_playing.png")
lines.append(f"logs={logs(pid or '0', 40)}")

q.adb("shell", "settings", "put", "system", "user_rotation", "0")
q.adb("shell", "settings", "put", "system", "accelerometer_rotation", "1")
Path("codec_test/yt_fix_report.txt").write_text(
    "\n".join(lines) + "\n", encoding="utf-8"
)
print("done")
