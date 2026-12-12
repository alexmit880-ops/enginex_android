import subprocess
import sys
import time
from pathlib import Path

sys.argv = ["quality_check.py", "aff312be"]
sys.path.insert(0, "codec_test")
import quality_check as q  # noqa: E402

ADB = q.ADB
lines = []


def dump(tag: str) -> list[dict]:
    nodes = q.dump_nodes()
    with open(f"codec_test/{tag}.txt", "w", encoding="utf-8") as f:
        for n in nodes:
            if n["text"]:
                f.write(f"{n['text']!r} @ {n['x']},{n['y']}\n")
    return nodes


def tap_tab(name: str) -> bool:
    nodes = q.dump_nodes()
    n = next(
        (x for x in nodes if x["text"].strip().lower().endswith(name.lower())),
        None,
    )
    lines.append(f"tab {name}={n is not None}")
    if n is not None:
        q.tap_node(n)
        time.sleep(2.5)
    return n is not None


def first_row(nodes: list[dict]) -> dict | None:
    skip = (
        "главная",
        "радио",
        "медиатека",
        "iptv",
        "youtube",
        "rutube",
        "волна",
        "избранное",
        "enginex",
        "все папки",
        "музыка",
        "видео",
        "песни",
        "артисты",
        "папки",
        "плейлисты",
        "загруженные",
        "подборки",
        "каналов",
        "станций",
        "ничего",
        "играет",
        "все жанры",
    )
    cands = [
        n
        for n in nodes
        if n["text"]
        and len(n["text"]) > 10
        and not any(s in n["text"].lower() for s in skip)
    ]
    return cands[0] if cands else None


def svc_state() -> str:
    r = subprocess.run(
        [
            ADB,
            "-s",
            "aff312be",
            "shell",
            "dumpsys activity services | grep -i -A2 enginex | head -20",
        ],
        capture_output=True,
        timeout=60,
    )
    return (r.stdout or b"").decode("utf-8", "replace").replace("\n", " ")[:300]


q.adb("shell", "input keyevent 224")
time.sleep(1)
q.adb("shell", "input swipe 720 2000 720 900 300")
time.sleep(1)
q.launch()
time.sleep(3)
q.shot("diag_home.png")
lines.append(f"service: {svc_state()}")
q.adb("shell", "logcat -c")

# --- Музыка ---
if tap_tab("медиатека"):
    time.sleep(2)
    q.shot("diag_music_list.png")
    row = first_row(dump("diag_music"))
    lines.append(f"music_row={row}")
    if row is not None:
        q.tap_node(row)
        time.sleep(5)
        q.shot("diag_music_play.png")

# --- IPTV ---
q.adb("shell", "input keyevent 4")
time.sleep(1)
if tap_tab("iptv"):
    time.sleep(3)
    q.shot("diag_iptv_list.png")
    row = first_row(dump("diag_iptv"))
    lines.append(f"iptv_row={row}")
    if row is not None:
        q.tap_node(row)
        time.sleep(6)
        q.shot("diag_iptv_play.png")
        q.adb("shell", "input keyevent 4")
        time.sleep(1.5)

# --- Радио ---
if tap_tab("радио"):
    time.sleep(4)
    q.shot("diag_radio_list.png")
    row = first_row(dump("diag_radio"))
    lines.append(f"radio_row={row}")
    if row is not None:
        q.tap_node(row)
        time.sleep(6)
        q.shot("diag_radio_play.png")

log = q.adb("exec-out", "logcat -d")
errs = [
    ln.strip()[:210]
    for ln in log.splitlines()
    if ("ExoPlaybackException" in ln or "Playback error" in ln) and "CamX" not in ln
]
lines.append(f"errors={len(errs)}")
for e in errs[:10]:
    lines.append(f"  ERR {e}")
Path("codec_test/diag_all_report.txt").write_text(
    "\n".join(lines) + "\n", encoding="utf-8"
)
print("done")
