import sys
import time

sys.argv = ["quality_check.py", "aff312be"]
sys.path.insert(0, "codec_test")
import quality_check as q  # noqa: E402


def poll_tab(label, tries=10):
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
        time.sleep(1)
    return None


q.adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
q.adb("shell", "settings", "put", "system", "user_rotation", "0")
time.sleep(1)
q.adb("shell", "input", "keyevent", "224")
time.sleep(1)
q.adb("shell", "input", "swipe", "720", "2000", "720", "700", "250")
q.launch()
time.sleep(5)
q.shot("ux_home.png")
for label, shot in [
    ("радио", "ux_radio.png"),
    ("медиатека", "ux_library.png"),
    ("iptv", "ux_iptv.png"),
    ("волна", "ux_wave.png"),
    ("избранное", "ux_favs.png"),
    ("rutube", "ux_rutube.png"),
]:
    tab = poll_tab(label)
    if tab is None:
        print(label, "NOT FOUND", flush=True)
        continue
    q.tap_node(tab)
    time.sleep(6)
    q.shot(shot)
    print(label, "ok", flush=True)

q.adb("shell", "settings", "put", "system", "accelerometer_rotation", "1")
print("done")
