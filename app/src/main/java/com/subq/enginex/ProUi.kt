package com.subq.enginex

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Диалог EngineX Pro: покупка, ввод ключа, статус лицензии. */
object ProUi {
    private const val FEATURES =
        "Видео в Android Auto и в машине, IPTV-плейлисты и эквалайзер."

    fun show(activity: Activity, onChanged: (() -> Unit)? = null) {
        val lic = Pro.current(activity)
        if (lic != null) showActive(activity, lic, onChanged) else showInactive(activity, onChanged)
    }

    private fun dp(activity: Activity, v: Int): Int =
        (v * activity.resources.displayMetrics.density).toInt()

    private fun showInactive(activity: Activity, onChanged: (() -> Unit)?) {
        val pad = dp(activity, 24)
        val keyInput = EditText(activity).apply {
            hint = "EX1-…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(false)
        }
        val error = TextView(activity).apply {
            setTextColor(0xFFFF8A80.toInt())
            textSize = 13f
            visibility = View.GONE
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(activity, 8), pad, 0)
            addView(
                TextView(activity).apply {
                    text = "$FEATURES\n\nЦена ${Pro.PRICE_LABEL} — один раз, навсегда. " +
                        "После оплаты вы получите ключ активации."
                    textSize = 15f
                }
            )
            addView(
                keyInput,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(activity, 16) },
            )
            addView(error)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("EngineX Pro")
            .setView(box)
            .setPositiveButton("Активировать", null)
            .setNeutralButton("Купить — ${Pro.PRICE_LABEL}", null)
            .setNegativeButton("Закрыть", null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val lic = Pro.activate(activity, keyInput.text.toString())
            if (lic == null) {
                error.text = "Ключ не подошёл. Проверьте, что скопировали его целиком."
                error.visibility = View.VISIBLE
            } else {
                Toast.makeText(activity, "EngineX Pro активирована", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                onChanged?.invoke()
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val url = Pro.CHECKOUT_URL
            if (url.isBlank()) {
                Toast.makeText(
                    activity,
                    "Ссылка на оплату ещё не настроена",
                    Toast.LENGTH_SHORT,
                ).show()
                return@setOnClickListener
            }
            runCatching {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }.onFailure {
                Toast.makeText(activity, "Не удалось открыть браузер", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showActive(activity: Activity, lic: Pro.License, onChanged: (() -> Unit)?) {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            .format(Date(lic.issuedAtSec * 1000L))
        val message = "$FEATURES\n\nЛицензия активна.\nЗаказ: ${lic.orderId}\n" +
            "Покупатель: ${lic.email}\nВыдан: $date"
        AlertDialog.Builder(activity)
            .setTitle("EngineX Pro ✓")
            .setMessage(message)
            .setPositiveButton("Закрыть", null)
            .setNeutralButton("Деактивировать") { _, _ ->
                Pro.deactivate(activity)
                Toast.makeText(activity, "EngineX Pro деактивирована", Toast.LENGTH_SHORT).show()
                onChanged?.invoke()
            }
            .show()
    }
}
