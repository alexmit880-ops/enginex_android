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


src = Path("C:/Users/btc/youtube_music_widget/bench/data/dub_tones.mkv")
lines.append(
    f"mkv_exists={src.exists()} size={src.stat().st_size if src.exists() else 0}"
)
if src.exists():
    r = subprocess.run(
        [ADB, "-s", "aff312be", "push", str(src), "/sdcard/Movies/dubtones.mkv"],
        capture_output=True,
        timeout=300,
    )
    lines.append(f"push_rc={r.returncode}")
    ls = q.adb("shell", "ls", "-l", "/sdcard/Movies/dubtones.mkv")
    lines.append(f"ls={ls.strip()[:120]!r}")
    ins = q.adb(
        "shell",
        "content",
        "insert",
        "--uri",
        "content://media/external/video/media",
        "--bind",
        "_data:s:/sdcard/Movies/dubtones.mkv",
        "--bind",
        "title:s:000Dubtones",
        "--bind",
        "mime_type:s:video/x-matroska",
        "--bind",
        "duration:i:4000",
    )
    lines.append(f"insert={ins.strip()[:160]!r}")

q.adb("shell", "input keyevent 224")
time.sleep(1)
q.adb("shell", "am", "force-stop", "com.subq.enginex")
q.adb("shell", "logcat", "-c")
q.launch()
time.sleep(6)

tab = poll_tab("медиатека")
lines.append(f"lib_tab={tab is not None}")
row = None
if tab is not None:
    q.tap_node(tab)
    time.sleep(3)
    seg = next(
        (n for n in q.dump_nodes() if n["text"].strip().lower() == "видео"), None
    )
    lines.append(f"video_seg={seg is not None}")
    if seg is not None:
        q.tap_node(seg)
        time.sleep(3)
    for _ in range(12):
        row = q.find_text(q.dump_nodes(), "000Dubtones")
        if row is not None:
            break
        time.sleep(1.5)
lines.append(f"row={row['text'][:60] if row else None!r}")
if row is not None:
    q.tap_node(row)
    time.sleep(8)
    q.shot("dub_phone.png")
    lines.append(f"session={session_lines()}")

r = subprocess.run(
    [ADB, "-s", "aff312be", "logcat", "-d", "-t", "900"],
    capture_output=True,
    timeout=120,
)
log = (r.stdout or b"").decode("utf-8", "replace")
keep = [
    ln.strip()[:230]
    for ln in log.splitlines()
    if "EngineXDub" in ln or "EngineXNPVid" in ln
]
lines.append(f"dub_log={keep[-10:]}")

Path("codec_test/dub_phone_report.txt").write_text(
    "\n".join(lines) + "\n", encoding="utf-8"
)
print("done")
