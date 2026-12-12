import sys
import time
from pathlib import Path

sys.argv = ["quality_check.py", "aff312be"]
sys.path.insert(0, "codec_test")
import quality_check as q  # noqa: E402

lines = []


def dump(tag: str) -> list[dict]:
    nodes = q.dump_nodes()
    with open(f"codec_test/{tag}.txt", "w", encoding="utf-8") as f:
        for n in nodes:
            if n["text"]:
                f.write(f"{n['text']!r} @ {n['x']},{n['y']}\n")
    return nodes


def tab_node(word: str):
    return next(
        (n for n in q.dump_nodes() if n["text"].strip().lower().endswith(word)),
        None,
    )


q.adb("shell", "input keyevent 224")
time.sleep(1)
q.launch()
time.sleep(3)

# --- Музыка: тап по настоящей строке песни ---
tab = tab_node("медиатека")
lines.append(f"lib_tab={tab is not None}")
if tab is not None:
    q.tap_node(tab)
    time.sleep(3)
    q.adb("shell", "input keyevent 111")  # скрыть клавиатуру, если открыта
    time.sleep(1)
    nodes = dump("diag2_music_list")
    bad = (
        "enginex",
        "медиатека",
        "музыка",
        "видео",
        "песни",
        "артисты",
        "папки",
        "плейлисты",
        "загруженные",
        "подборки",
        "главная",
        "радио",
        "iptv",
        "youtube",
        "rutube",
        "волна",
        "избранное",
        "по названию",
        "ничего не играет",
    )
    rows = [
        n
        for n in nodes
        if n["text"]
        and len(n["text"]) > 8
        and not any(b in n["text"].lower() for b in bad)
        and ":" not in n["text"][:12]
        and n["y"] > 800
    ]
    lines.append(
        f"music_rows={len(rows)} first={rows[0]['text'][:60] if rows else None!r}"
    )
    if rows:
        q.tap_node(rows[0])
        time.sleep(4)
        q.shot("diag2_music_play.png")
        nodes2 = q.dump_nodes()
        now = [n["text"] for n in nodes2 if "играет" in n["text"].lower()]
        lines.append(f"now_playing_texts={now[:3]}")
        q.adb("shell", "input keyevent 4")
        time.sleep(1)

# --- IPTV: второй канал после скролла ---
tab = tab_node("iptv")
lines.append(f"iptv_tab={tab is not None}")
if tab is not None:
    q.tap_node(tab)
    time.sleep(3)
    dump("diag2_iptv_list")
    w, h = q.screen_wh()
    q.adb("shell", f"input swipe {w // 2} {int(h * 0.6)} {w // 2} {int(h * 0.35)} 400")
    time.sleep(1.5)
    nodes = dump("diag2_iptv_list2")
    bad = (
        "enginex",
        "iptv",
        "каналов",
        "главная",
        "радио",
        "медиатека",
        "youtube",
        "rutube",
        "волна",
        "избранное",
        "плейлист",
        "загрузить",
        "все жанры",
    )
    rows = [
        n
        for n in nodes
        if n["text"]
        and len(n["text"]) > 6
        and not any(b in n["text"].lower() for b in bad)
        and ":" not in n["text"][:10]
        and n["y"] > 700
    ]
    lines.append(
        f"iptv_rows={len(rows)} first={rows[0]['text'][:60] if rows else None!r}"
    )
    if rows:
        q.tap_node(rows[0])
        time.sleep(6)
        q.shot("diag2_iptv_ch.png")
        q.adb("shell", "input keyevent 111")
        time.sleep(1)
        q.shot("diag2_iptv_ch2.png")

log = q.adb("exec-out", "logcat -d")
errs = [
    ln.strip()[:200]
    for ln in log.splitlines()
    if ("ExoPlaybackException" in ln or "EngineXNPVid" in ln) and "CamX" not in ln
]
lines.append(f"errors={len(errs)}")
for e in errs[-6:]:
    lines.append(f"  ERR {e}")
Path("codec_test/diag2_report.txt").write_text(
    "\n".join(lines) + "\n", encoding="utf-8"
)
print("done")
