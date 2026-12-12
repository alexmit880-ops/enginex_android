import struct
import subprocess
import sys
import threading
import time
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.argv = ["quality_check.py", "emulator-5554"]
sys.path.insert(0, "codec_test")
import quality_check as q  # noqa: E402

ADB = q.ADB
lines = []

server = ThreadingHTTPServer(
    ("0.0.0.0", 8765), partial(SimpleHTTPRequestHandler, directory="codec_test")
)
threading.Thread(target=server.serve_forever, daemon=True).start()
lines.append("http server on 8765")


def dump(tag: str) -> list[dict]:
    nodes = q.dump_nodes()
    with open(f"codec_test/{tag}.txt", "w", encoding="utf-8") as f:
        for n in nodes:
            if n["text"]:
                f.write(f"{n['text']!r} @ {n['x']},{n['y']}\n")
    return nodes


def tap_text(needle: str, tag: str = "") -> bool:
    n = q.find_text(q.dump_nodes(), needle)
    lines.append(f"tap {needle!r} -> {n is not None} {tag}")
    if n is not None:
        q.tap_node(n)
    return n is not None


q.adb("shell", "input keyevent 224")
time.sleep(1)
q.adb("shell", "settings put system accelerometer_rotation 1")
q.adb("shell", "settings delete system user_rotation")
time.sleep(1)
for _ in range(4):
    p = q.shot("orient_probe.png")
    data = p.read_bytes()[:24]
    w, h = struct.unpack(">II", data[16:24])
    if h > w:
        break
    subprocess.run(
        [ADB, "-s", "emulator-5554", "emu", "rotate"], capture_output=True, timeout=30
    )
    time.sleep(1.5)

q.launch()
time.sleep(2)
# вкладка IPTV точным поиском по краю текста
nodes = q.dump_nodes()
tab = next(
    (n for n in nodes if n["text"].strip().upper().endswith("IPTV") and n["y"] > 1200),
    None,
)
lines.append(f"iptv_tab={tab is not None}")
if tab is not None:
    q.tap_node(tab)
time.sleep(3)
q.shot("iptv_pl_initial.png")
nodes = dump("iptv_pl_initial")
status = q.find_text(nodes, "каналов")
lines.append(f"status_initial={status['text'] if status else None}")

# диалог добавления по URL
url_btn = next(
    (n for n in q.dump_nodes() if n["text"].strip().upper().startswith("URL")), None
)
lines.append(f"url_btn={url_btn is not None}")
if url_btn is not None:
    q.tap_node(url_btn)
    time.sleep(2)
    q.shot("iptv_pl_dialog.png")
    name_field = q.find_text(q.dump_nodes(), "название плейлиста")
    lines.append(f"name_field={name_field is not None}")
    if name_field is not None:
        q.tap_node(name_field)
        time.sleep(1)
        q.adb("shell", "input text 'Test999'")
        time.sleep(1)
    url_field = q.find_text(q.dump_nodes(), "playlist.m3u")
    lines.append(f"url_field={url_field is not None}")
    if url_field is not None:
        q.tap_node(url_field)
        time.sleep(1)
        q.adb("shell", "input text 'http://10.0.2.2:8765/test.m3u'")
        time.sleep(1)
    q.adb("shell", "input keyevent 111")  # спрятать клавиатуру, диалог должен остаться
    time.sleep(1.5)
    if tap_text("загрузить", "dialog positive"):
        time.sleep(6)
        nodes = dump("iptv_pl_added")
        st = q.find_text(nodes, "каналов")
        lines.append(f"status_added={st['text'] if st else None}")
        q.shot("iptv_pl_added.png")

# переключение спиннера обратно на Мои IPTV
spin = q.find_text(q.dump_nodes(), "test999")
lines.append(f"spinner_shows_test999={spin is not None}")
if spin is not None:
    q.tap_node(spin)
    time.sleep(2)
    q.shot("iptv_pl_dropdown.png")
    if tap_text("Мои IPTV", "dropdown item"):
        time.sleep(2.5)
        nodes = dump("iptv_pl_switched")
        st = q.find_text(nodes, "каналов")
        lines.append(f"status_switched={st['text'] if st else None}")
        q.shot("iptv_pl_switched.png")

Path("codec_test/iptv_pl_report.txt").write_text(
    "\n".join(lines) + "\n", encoding="utf-8"
)
print("done")
