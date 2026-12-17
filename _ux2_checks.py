import sys
import time

sys.argv = ["quality_check.py", "aff312be"]
sys.path.insert(0, "codec_test")
import quality_check as q  # noqa: E402

q.adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
q.adb("shell", "settings", "put", "system", "user_rotation", "0")
time.sleep(1)
q.launch()
time.sleep(4)

for n in q.dump_nodes():
    if n["clickable"] and len(n["text"]) < 30 and n["text"].strip():
        print(repr(n["text"]), n["x"], n["y"], flush=True)


def tap_label(label, swipe=None):
    for _ in range(4):
        m = next(
            (
                x
                for x in q.dump_nodes()
                if label.upper() in x["text"].upper()
                and x["clickable"]
                and 0 <= x["x"] < 1440
            ),
            None,
        )
        if m:
            print("tap", label, "at", m["x"], m["y"], repr(m["text"]), flush=True)
            q.tap_node(m)
            return True
        if swipe:
            q.adb("shell", "input", "swipe", *swipe)
            time.sleep(1.5)
    print("NOT FOUND", label, flush=True)
    return False


tap_label("RUTUBE", swipe=["1200", "2820", "500", "2820", "300"])
time.sleep(4)
q.shot("ux2_rutube2.png")
print(
    "search hints:",
    [x["text"] for x in q.dump_nodes() if "Поиск на" in x["text"]],
    flush=True,
)

tap_label("ГЛАВНАЯ", swipe=["300", "2820", "1200", "2820", "300"])
time.sleep(4)

pause = next((x for x in q.dump_nodes() if x["text"].strip() == "❚❚"), None)
print("pause node:", (pause["x"], pause["y"]) if pause else None, flush=True)
if pause:
    q.tap_node(pause)
    time.sleep(3)
    q.shot("ux2_paused.png")
    print(
        "after pause:",
        [x["text"] for x in q.dump_nodes() if x["text"].strip() in ("▶", "❚❚", "■")],
        flush=True,
    )

stop = next((x for x in q.dump_nodes() if x["text"].strip() == "■"), None)
print("stop node:", (stop["x"], stop["y"]) if stop else None, flush=True)
if stop:
    q.tap_node(stop)
    time.sleep(3)
    q.shot("ux2_stopped.png")
    print(
        "after stop:",
        [
            x["text"]
            for x in q.dump_nodes()
            if x["text"].strip() in ("▶", "❚❚", "■", "Остановлено", "Ничего не играет")
        ],
        flush=True,
    )

q.adb("shell", "settings", "put", "system", "accelerometer_rotation", "1")
print("done")
