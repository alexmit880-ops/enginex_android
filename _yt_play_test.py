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
    res = []
    grab = False
    for ln in out.splitlines():
        if "com.subq.enginex" in ln:
            grab = True
        if grab and ("state=PlaybackState" in ln or "description=" in ln):
            res.append(ln.strip()[:210])
            if len(res) >= 2:
                break
    return res


def keep_log(tags, n=60):
    r = subprocess.run(
        [ADB, "-s", "aff312be", "logcat", "-d", "-t", "1500"],
        capture_output=True,
        timeout=120,
    )
    out = (r.stdout or b"").decode("utf-8", "replace")
    sel = [ln.strip()[:230] for ln in out.splitlines() if any(t in ln for t in tags)]
    return sel[-n:]


# приложение уже запущено на вкладке YOUTUBE из предыдущего теста
subprocess.run([ADB, "-s", "aff312be", "logcat", "-c"], capture_output=True, timeout=60)
t0 = time.time()
field = q.find_text(q.dump_nodes(), "Поиск на YouTube")
lines.append(f"field={field}")
if field is not None:
    q.tap_node(field)
    time.sleep(1.5)
    q.adb("shell", "input", "text", "Alan%sWalker%sFaded")
    time.sleep(1)
    btn = q.find_text(q.dump_nodes(), "НАЙТИ")
    lines.append(f"find_btn={btn is not None}")
    if btn is not None:
        q.tap_node(btn)
time.sleep(7)
lines.append(f"search_wait={time.time() - t0:.0f}s")
q.shot("yt_search.png")
nodes = q.dump_nodes()
texts = [n["text"] for n in nodes if n["text"].strip()]
lines.append(f"texts_after_search={texts[:30]}")
lines.append(f"search_log={keep_log(['EngineXYT', 'EngineXInv', 'innertube'], 30)}")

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
lines.append(f"row={row['text'][:70] if row else None!r}")
if row is not None:
    t1 = time.time()
    q.tap_node(row)
    for i in range(10):
        time.sleep(2)
        sl = session_lines()
        lines.append(f"t+{(time.time() - t1):.0f}s session={sl}")
        if any("state=PLAYING" in x for x in sl):
            break
    q.shot("yt_playing.png")
    time.sleep(3)
    q.shot("yt_playing2.png")
lines.append(
    f"play_log={keep_log(['EngineXYT', 'EngineXInv', 'NewPipe', 'resolve'], 50)}"
)

Path("codec_test/yt_play_report.txt").write_text(
    "\n".join(lines) + "\n", encoding="utf-8"
)
print("done")
