import subprocess
import sys
import time
from pathlib import Path

sys.argv = ["quality_check.py", "aff312be"]
sys.path.insert(0, "codec_test")
import quality_check as q  # noqa: E402

ADB = q.ADB
lines = []


def keep_log(tag, n=40):
    r = subprocess.run(
        [ADB, "-s", "aff312be", "logcat", "-d", "-t", "1200"],
        capture_output=True,
        timeout=120,
    )
    out = (r.stdout or b"").decode("utf-8", "replace")
    sel = [ln.strip()[:230] for ln in out.splitlines() if tag in ln]
    return sel[-n:]


def poll_tab(label, tries=12, delay=1.0):
    for _ in range(tries):
        n = next(
            (
                x
                for x in q.dump_nodes()
                if x["clickable"] and x["text"].strip().upper().endswith(label.upper())
            ),
            None,
        )
        if n is not None:
            return n
        time.sleep(delay)
    return None


q.adb("shell", "input keyevent 224")
time.sleep(1)
q.adb("shell", "input swipe 720 1800 720 600 300")
time.sleep(1)
q.adb("shell", "am force-stop com.subq.enginex")
subprocess.run([ADB, "-s", "aff312be", "logcat", "-c"], capture_output=True, timeout=60)
q.launch()
time.sleep(5)

tab = poll_tab("youtube")
lines.append(f"yt_tab={tab is not None} tab_text={tab['text'][:40] if tab else None!r}")
t0 = time.time()
if tab is not None:
    q.tap_node(tab)
    time.sleep(8)
lines.append(f"after_tap_wait={time.time() - t0:.0f}s")
q.shot("yt_phone_tab.png")
nodes = q.dump_nodes()
texts = [n["text"] for n in nodes if n["text"].strip()]
lines.append(f"texts={texts[:40]}")
lines.append(f"yt_log={keep_log('EngineXYT', 25)}")
lines.append(f"inv_log={keep_log('EngineXInv', 25)}")

Path("codec_test/yt_phone_report.txt").write_text(
    "\n".join(lines) + "\n", encoding="utf-8"
)
print("done")
