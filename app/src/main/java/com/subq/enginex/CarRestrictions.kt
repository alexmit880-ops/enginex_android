package com.subq.enginex

import android.car.Car
import android.car.drivingstate.CarUxRestrictions
import android.car.drivingstate.CarUxRestrictionsManager
import android.content.Context

/**
 * UX-ограничения AAOS. Класс грузится только на автомобильной системе
 * (вызывающий код сначала проверяет FEATURE_AUTOMOTIVE): на телефоне
 * android.car API отсутствуют.
 */
class CarRestrictions(context: Context, private val onChange: (restricted: Boolean) -> Unit) {

    private val appContext = context.applicationContext
    private var car: Car? = null
    private var manager: CarUxRestrictionsManager? = null

    private val listener = object : CarUxRestrictionsManager.OnUxRestrictionsChangedListener {
        override fun onUxRestrictionsChanged(restrictions: CarUxRestrictions) {
            android.util.Log.e(
                "EngineXCarVideo",
                "uxr changed: distractionOptimization=${restrictions.isRequiresDistractionOptimization}",
            )
            onChange(restrictions.isRequiresDistractionOptimization)
        }
    }

    fun start() {
        try {
            val c = Car.createCar(appContext) ?: return
            car = c
            // Car.createCar подключается асинхронно: менеджер может появиться не сразу
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            var attempts = 0
            fun tryBind() {
                attempts++
                val m = car?.getCarManager(Car.CAR_UX_RESTRICTION_SERVICE) as? CarUxRestrictionsManager
                if (m != null) {
                    manager = m
                    android.util.Log.e("EngineXCarVideo", "ux restrictions bound")
                    onChange(m.currentCarUxRestrictions.isRequiresDistractionOptimization)
                    m.registerListener(listener)
                } else if (attempts < 40) {
                    handler.postDelayed({ tryBind() }, 500)
                } else {
                    android.util.Log.w("EngineXCarVideo", "ux restrictions manager unavailable after retries")
                }
            }
            tryBind()
        } catch (e: Exception) {
            android.util.Log.w("EngineXCarVideo", "ux restrictions unavailable: ${e.message}")
        }
    }

    fun stop() {
        try {
            manager?.unregisterListener()
            car?.disconnect()
        } catch (e: Exception) {
            android.util.Log.w("EngineXCarVideo", "ux restrictions teardown: ${e.message}")
        }
        manager = null
        car = null
    }
}
