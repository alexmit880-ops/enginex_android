"""Качество видео/звука на устройстве: кодек-репродукция + кадр + ошибки.

Использование: python quality_check.py <serial> [sample1 sample2 ...]
Без аргументов - все q_*/test_* в папке CodecTest.
"""

from __future__ import annotations

import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

FFMPEG = r"C:\ffmpeg\bin\ffmpeg.exe"
ADB = str(Path.home() / "AppData/Local/Android/Sdk/platform-tools/adb.exe")
PKG = "com.subq.enginex"
SHOTS = Path("codec_test/shots")
SHOTS.mkdir(exist_ok=True)
SERIAL = sys.argv[1]
ONLY = sys.argv[2:]


def adb(*args: str, timeout: int = 60) -> str:
    r = subprocess.run([ADB, "-s", SERIAL, *args], capture_output=True, timeout=timeout)
    return (r.stdout or b"").decode("utf-8", "replace") + (r.stderr or b"").decode(
        "utf-8", "replace"
    )


def dump_nodes() -> list[dict]:
    adb("shell", "uiautomator dump /sdcard/ui.xml >/dev/null 2>&1")
    xml = adb("exec-out", "cat /sdcard/ui.xml")
    try:
        root = ET.fromstring(xml)
    except Exception:
        return []
    nodes = []
    for n in root.iter("node"):
        b = n.get("bounds") or ""
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b)
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            nodes.append(
                {
                    "text": n.get("text") or "",
                    "desc": n.get("content-desc") or "",
                    "x": (x1 + x2) // 2,
                    "y": (y1 + y2) // 2,
                    "clickable": n.get("clickable") == "true",
                }
            )
    return nodes


def tap_node(node: dict) -> None:
    adb("shell", f"input tap {node['x']} {node['y']}")


def find_text(nodes: list[dict], needle: str) -> dict | None:
    hit = [n for n in nodes if needle.lower() in n["text"].lower()]
    return hit[0] if hit else None


def shot(name: str) -> Path:
    p = SHOTS / name
    data = subprocess.run(
        [ADB, "-s", SERIAL, "exec-out", "screencap", "-p"],
        capture_output=True,
        timeout=60,
    ).stdout
    p.write_bytes(data)
    return p


def launch() -> None:
    adb("shell", f"am force-stop {PKG}")
    adb("shell", f"am start -n {PKG}/.MainActivity >/dev/null")
    time.sleep(3)


def goto_videos() -> bool:
    tab = None
    for _ in range(10):
        tab = find_text(dump_nodes(), "медиатека") or find_text(dump_nodes(), "media")
        if tab is not None:
            break
        time.sleep(1.5)
    if tab is None:
        return False
    tap_node(tab)
    time.sleep(1.5)
    seg = find_text(dump_nodes(), "видео")
    if seg is None:
        return False
    tap_node(seg)
    for _ in range(12):
        time.sleep(1.5)
        if find_text(dump_nodes(), "все папки") is not None:
            return True
    return False


_WH: tuple[int, int] | None = None


def screen_wh() -> tuple[int, int]:
    global _WH
    if _WH is None:
        m = re.search(r"(\d+)x(\d+)", adb("shell", "wm size"))
        _WH = (int(m.group(1)), int(m.group(2))) if m else (1080, 2400)
    return _WH


def open_sample(title: str) -> bool:
    w, h = screen_wh()
    for _ in range(35):
        node = find_text(dump_nodes(), title)
        if node is not None:
            tap_node(node)
            return True
        adb(
            "shell",
            f"input swipe {w // 2} {int(h * 0.66)} {w // 2} {int(h * 0.40)} 700",
        )
        time.sleep(1.2)
    return False


def frame_stats(png: Path) -> tuple[float, float]:
    r = subprocess.run(
        [
            FFMPEG,
            "-v",
            "info",
            "-i",
            str(png),
            "-vf",
            "signalstats,metadata=print:key=lavfi.signalstats.YAVG",
            "-frames:v",
            "1",
            "-f",
            "null",
            "-",
        ],
        capture_output=True,
        text=True,
        timeout=60,
    )
    m = re.search(r"lavfi\.signalstats\.YAVG=([\d.]+)", r.stderr)
    return (float(m.group(1)) if m else -1.0, 0.0)


def psnr(a: Path, b: Path) -> float:
    r = subprocess.run(
        [
            FFMPEG,
            "-v",
            "info",
            "-i",
            str(a),
            "-i",
            str(b),
            "-filter_complex",
            "psnr",
            "-frames:v",
            "1",
            "-f",
            "null",
            "-",
        ],
        capture_output=True,
        text=True,
        timeout=60,
    )
    m = re.search(r"average:([\d.]+|inf)", r.stderr)
    if not m:
        return -1.0
    return float("inf") if m.group(1) == "inf" else float(m.group(1))


def check_sample(title: str) -> str:
    launch()
    if not goto_videos():
        return f"FAIL {title}: не открыл Медиатека->Видео"
    adb("shell", "logcat -c")
    if not open_sample(title):
        return f"FAIL {title}: нет в списке"
    time.sleep(1.2)
    s1 = shot(f"{title}_1.png")
    time.sleep(2.5)
    s2 = shot(f"{title}_2.png")
    yavg, _ = frame_stats(s2)
    diff = psnr(s1, s2)
    time.sleep(1)
    log = adb("exec-out", "logcat -d")

    def own(ln: str) -> bool:
        return "ExoPlayerImplInternal" in ln or "EngineXVid" in ln

    errs = [
        ln.strip()[:160]
        for ln in log.splitlines()
        if own(ln)
        and (
            "ERROR_CODE" in ln or "ExoPlaybackException" in ln or "Playback error" in ln
        )
    ]
    err_lines = [
        ln.strip()
        for ln in log.splitlines()
        if own(ln)
        and any(
            k in ln
            for k in (
                "ERROR_CODE",
                "ExoPlaybackException",
                "Playback error",
                "Source error",
            )
        )
    ]
    detail = [
        ln.strip()
        for ln in log.splitlines()
        if any(k in ln for k in ("MediaCodec", "decoder", "Decoder"))
    ]
    (SHOTS / f"{title}_logcat.txt").write_text(
        "\n".join(err_lines[:60] + detail[:80]), encoding="utf-8"
    )
    playing = 0 < diff < 50
    if playing and yavg > 5 and not err_lines:
        verdict = "PASS"
    elif playing and yavg > 5 and not any("Source error" in l for l in err_lines):
        verdict = "PARTIAL"
    else:
        verdict = "FAIL"
    return (
        f"{verdict} {title}: YAVG={yavg:.1f} PSNR(кадры)={diff} "
        f"ошибок={len(errs)}" + (f" | {errs[0]}" if errs else "")
    )


def check_folders() -> str:
    launch()
    if not goto_videos():
        return "FAIL папки: не открыл Медиатека->Видео"
    shot("folders.png")
    time.sleep(1)
    nodes = dump_nodes()
    chip = find_text(nodes, "все папки")
    if chip is not None:
        w, _h = screen_wh()
        for _ in range(4):
            adb(
                "shell",
                f"input swipe {int(w * 0.8)} {chip['y']} {int(w * 0.25)} {chip['y']} 400",
            )
            time.sleep(0.7)
        nodes = dump_nodes()
    texts = " | ".join(n["text"] for n in nodes if n["text"])
    ok_chip = "Все папки" in texts
    ok_folder = "CodecTest" in texts
    return (
        f"{'PASS' if ok_chip and ok_folder else 'FAIL'} папки видео: "
        f"чип 'Все папки'={ok_chip}, папка CodecTest={ok_folder}"
    )


def check_iptv() -> str:
    launch()
    node = find_text(dump_nodes(), "iptv")
    if node is None:
        return "FAIL IPTV: нет вкладки"
    tap_node(node)
    status = "?"
    for _ in range(8):
        time.sleep(1.5)
        nodes = dump_nodes()
        status = next((n["text"] for n in nodes if "канал" in n["text"].lower()), "?")
        if status != "?":
            break
    w, h = screen_wh()
    t0 = time.time()
    for _ in range(8):
        adb(
            "shell",
            f"input swipe {w // 2} {int(h * 0.75)} {w // 2} {int(h * 0.28)} 180",
        )
        time.sleep(0.35)
    shot("iptv_scroll.png")
    dt = time.time() - t0
    return f"INFO IPTV: '{status}', 8 свайпов за {dt:.1f}с (скриншот iptv_scroll.png - видна полоса)"


def main() -> None:
    samples = ONLY or [
        "q_h264_1080p60",
        "q_hevc10_1080p",
        "q_vp9_1440p",
        "q_av1_360p",
        "q_truehd",
        "test_ac3",
        "test_dts",
        "test_flv",
        "test_mpeg4p2",
        "test_mpeg2",
        "test_wmv",
    ]
    lines = [check_folders()]
    for s in samples:
        lines.append(check_sample(s))
    lines.append(check_iptv())
    out = "\n".join(lines) + "\n"
    Path("codec_test/quality_report.txt").write_text(out, encoding="utf-8")
    print(out)


if __name__ == "__main__":
    main()
