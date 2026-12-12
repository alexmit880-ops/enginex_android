import subprocess
import sys
import time
from pathlib import Path

sys.argv = ["quality_check.py", "aff312be"]
sys.path.insert(0, "codec_test")
import quality_check as q  # noqa: E402

ADB = q.ADB
lines = []


def session_lines():
    r = subprocess.run(
        [ADB, "-s", "aff312be", "shell", "dumpsys", "media_session"],
        capture_output=True,
        timeout=120,
    )
    out = (r.stdout or b"").decode("utf-8", "replace")
    return [
        ln.strip()[:200]
        for ln in out.splitlines()
        if "state=PlaybackState" in ln or "description=" in ln
    ][:4]


def poll_tab(label, tries=10, delay=1.0):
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
# назад из NP в главное окно (если мы там)
q.adb("shell", "input", "keyevent", "4")
time.sleep(2)

tab = poll_tab("радио")
lines.append(f"radio_tab={tab is not None}")
if tab is not None:
    q.tap_node(tab)
    time.sleep(4)
    humor = None
    for _ in range(16):
        humor = q.find_text(q.dump_nodes(), "Юмор")
        if humor is not None:
            break
        time.sleep(1.5)
    nodes = q.dump_nodes()
    lines.append(f"humor={humor['text'][:50] if humor else None!r}")
    lines.append(f"radio_texts={[n['text'][:45] for n in nodes if n['text']][:18]}")
    q.shot("radio2_list.png")
    if humor is not None:
        q.tap_node(humor)
        time.sleep(8)
        q.shot("radio2_humor.png")
        lines.append(f"session={session_lines()}")

r = subprocess.run(
    [ADB, "-s", "aff312be", "logcat", "-d", "-t", "700"],
    capture_output=True,
    timeout=120,
)
log = (r.stdout or b"").decode("utf-8", "replace")
keep = [ln.strip()[:240] for ln in log.splitlines() if "EngineXRadio" in ln]
lines.append(f"probe_log={keep[-4:]}")

Path("codec_test/radio2_report.txt").write_text(
    "\n".join(lines) + "\n", encoding="utf-8"
)
print("done")
