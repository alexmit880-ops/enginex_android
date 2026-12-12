from pathlib import Path

p = Path("app/src/main/java/com/subq/enginex/NowPlayingActivity.kt")
s = p.read_text(encoding="utf-8")
done, failed = [], []


def rep(label, old, new):
    global s
    n = s.count(old)
    if n != 1:
        failed.append(f"{label} ({n})")
        return
    s = s.replace(old, new)
    done.append(label)


rep(
    "apply_scale_auto",
    "    private fun applyScaleMode(save: Boolean = false) {\n"
    "        val modes = intArrayOf(\n"
    "            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT,\n"
    "            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM,\n"
    "            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL,\n"
    "        )\n"
    '        val names = arrayOf("Вписать", "Заполнить", "Растянуть")\n'
    "        if (::playerViewNp.isInitialized) {\n"
    "            playerViewNp.resizeMode = modes[scaleMode.coerceIn(0, 2)]\n"
    "        }\n"
    "        if (::btnVScale.isInitialized) btnVScale.text = names[scaleMode.coerceIn(0, 2)]",
    "    private fun applyScaleMode(save: Boolean = false) {\n"
    '        val names = arrayOf("Вписать", "Заполнить", "Растянуть", "Авто")\n'
    "        val mode = scaleMode.coerceIn(0, 3)\n"
    "        val effective = if (mode == 3) {\n"
    "            // Авто: заполнять, только если обрезка не больше ~38% кадра,\n"
    "            // иначе вписать целиком (портрет + широкое видео не резать сильно).\n"
    "            // Соотношение считается из фактических размеров окна и видео —\n"
    "            // работает на любом разрешении экрана.\n"
    "            val vw = if (::playerViewNp.isInitialized) playerViewNp.width else 0\n"
    "            val vh = if (::playerViewNp.isInitialized) playerViewNp.height else 0\n"
    "            val vs = videoPlayer?.videoSize\n"
    "            val va = if (vs != null && vs.height > 0) {\n"
    "                (vs.width.toFloat() / vs.height.toFloat()) * vs.pixelWidthHeightRatio\n"
    "            } else {\n"
    "                0f\n"
    "            }\n"
    "            if (vw > 0 && vh > 0 && va > 0f) {\n"
    "                val viewAspect = vw.toFloat() / vh.toFloat()\n"
    "                val visible = minOf(viewAspect / va, va / viewAspect)\n"
    "                if (visible >= 0.62f) {\n"
    "                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM\n"
    "                } else {\n"
    "                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT\n"
    "                }\n"
    "            } else if (resources.configuration.orientation ==\n"
    "                android.content.res.Configuration.ORIENTATION_PORTRAIT\n"
    "            ) {\n"
    "                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT\n"
    "            } else {\n"
    "                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM\n"
    "            }\n"
    "        } else {\n"
    "            intArrayOf(\n"
    "                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT,\n"
    "                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM,\n"
    "                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL,\n"
    "            )[mode]\n"
    "        }\n"
    "        if (::playerViewNp.isInitialized) {\n"
    "            playerViewNp.resizeMode = effective\n"
    "        }\n"
    "        if (::btnVScale.isInitialized) btnVScale.text = names[mode]",
)
rep(
    "pref_default_auto",
    '            .getInt("np_scale_mode", 1)',
    '            .getInt("np_scale_mode", 3)',
)
rep(
    "cycle_4",
    "            scaleMode = (scaleMode + 1) % 3",
    "            scaleMode = (scaleMode + 1) % 4",
)
rep(
    "layout_listener",
    "        applyScaleMode()\n        surfaceVlc = findViewById(R.id.surface_vlc_np)",
    "        applyScaleMode()\n"
    "        playerViewNp.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->\n"
    "            if (scaleMode == 3) applyScaleMode()\n"
    "        }\n"
    "        surfaceVlc = findViewById(R.id.surface_vlc_np)",
)
rep(
    "videosize_listener",
    "                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {\n"
    "                    DubPref.applyToPlayer(p, this@NowPlayingActivity)\n"
    "                }",
    "                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {\n"
    "                    DubPref.applyToPlayer(p, this@NowPlayingActivity)\n"
    "                }\n\n"
    "                override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {\n"
    "                    if (scaleMode == 3) applyScaleMode()\n"
    "                }",
)
rep(
    "config_changed_auto",
    "    override fun onConfigurationChanged(newConfig: Configuration) {\n"
    "        super.onConfigurationChanged(newConfig)\n"
    "        if (!videoMode) recreate()\n"
    "    }",
    "    override fun onConfigurationChanged(newConfig: Configuration) {\n"
    "        super.onConfigurationChanged(newConfig)\n"
    "        if (!videoMode) {\n"
    "            recreate()\n"
    "        } else if (scaleMode == 3) {\n"
    "            // экран повернули — авто-масштаб пересчитать под новое соотношение сторон\n"
    "            applyScaleMode()\n"
    "        }\n"
    "    }",
)

p.write_text(s, encoding="utf-8")
print("done:", done)
print("failed:", failed or "none")
