import sys
import time

sys.argv = ["quality_check.py", "aff312be"]
sys.path.insert(0, "codec_test")
import quality_check as q  # noqa: E402

q.adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
q.adb("shell", "settings", "put", "system", "user_rotation", "0")
time.sleep(1)
q.launch()
time.sleep(5)

row = next((x for x in q.dump_nodes() if "Groove Salad" in x["text"]), None)
print("row:", (row["x"], row["y"]) if row else None, flush=True)
q.tap_node(row)
time.sleep(10)
nodes = q.dump_nodes()
btns = [x["text"] for x in nodes if x["text"].strip() in ("▶", "❚❚", "■", "|◀", "▶|")]
print("playing buttons:", btns, flush=True)
q.shot("ux2_playing2.png")

pause = next((x for x in nodes if x["text"].strip() == "❚❚"), None)
if pause:
    q.tap_node(pause)
    time.sleep(3)
    nodes = q.dump_nodes()
    print(
        "paused buttons:",
        [x["text"] for x in nodes if x["text"].strip() in ("▶", "❚❚", "■")],
        flush=True,
    )
    q.shot("ux2_paused2.png")
else:
    print("NO PAUSE NODE", flush=True)

stop = next((x for x in q.dump_nodes() if x["text"].strip() == "■"), None)
print("stop node:", (stop["x"], stop["y"]) if stop else None, flush=True)
if stop:
    q.tap_node(stop)
    time.sleep(3)
    nodes = q.dump_nodes()
    print(
        "stopped buttons:",
        [x["text"] for x in nodes if x["text"].strip() in ("▶", "❚❚", "■")],
        "now-labels:",
        [
            x["text"]
            for x in nodes
            if "Остановлено" in x["text"] or "Ничего" in x["text"]
        ],
        flush=True,
    )
    q.shot("ux2_stopped2.png")

print("done")
