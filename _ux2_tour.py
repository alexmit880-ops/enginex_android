import sys
import time

sys.argv = ["quality_check.py", "aff312be"]
sys.path.insert(0, "codec_test")
import quality_check as q  # noqa: E402


def find_label(label, tries=6):
    for _ in range(tries):
        n = next(
            (
                x
                for x in q.dump_nodes()
                if x["clickable"]
                and label.upper() in x["text"].upper()
                and len(x["text"]) < 30
            ),
            None,
        )
        if n is not None:
            return n
        time.sleep(0.8)
    return None


def open_tab(label):
    n = find_label(label)
    if n is None:
        # прокручиваем нижнюю ленту вкладок влево и повторяем
        for _ in range(3):
            q.adb("shell", "input", "swipe", "1200", "2820", "250", "2820", "300")
            time.sleep(1)
            n = find_label(label, tries=3)
            if n is not None:
                break
    if n is None:
        print(label, "NOT FOUND", flush=True)
        return False
    q.tap_node(n)
    time.sleep(4)
    print(label, "tapped", flush=True)
    return True


def shot(name):
    q.shot(name)
    print("shot", name, flush=True)


q.adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
q.adb("shell", "settings", "put", "system", "user_rotation", "0")
time.sleep(1)
q.adb("shell", "input", "keyevent", "224")
time.sleep(1)
q.adb("shell", "input", "swipe", "720", "2000", "720", "700", "250")
q.launch()
time.sleep(5)

# 1) играем первую станцию на главной -> транспорт должен появиться
row = next((x for x in q.dump_nodes() if "Groove Salad" in x["text"]), None)
if row:
    q.tap_node(row)
    time.sleep(10)
    shot("ux2_playing.png")
    print(
        "now nodes:",
        [(x["text"][:40], x["clickable"]) for x in q.dump_nodes() if x["text"].strip()][
            -6:
        ],
        flush=True,
    )
else:
    print("Groove row NOT FOUND", flush=True)

# 2) вкладки
open_tab("Избранное")
shot("ux2_favs.png")

open_tab("Радио")
shot("ux2_radio.png")

open_tab("Медиатека")
time.sleep(4)
shot("ux2_library.png")

open_tab("IPTV")
shot("ux2_iptv.png")

open_tab("Rutube")
shot("ux2_rutube.png")

open_tab("YouTube")
shot("ux2_youtube.png")

open_tab("Главная")
shot("ux2_home2.png")

q.adb("shell", "settings", "put", "system", "accelerometer_rotation", "1")
print("done")
