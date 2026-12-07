package com.example.appapy

import android.app.Activity
import android.widget.TextView
import androidx.core.content.ContextCompat

object UiHelper {
    fun highlightNav(activity: Activity, activeId: Int) {
        val ids = listOf(R.id.navHome, R.id.navCharge, R.id.navHistory, R.id.navSettings)
        ids.forEach { id ->
            val view = activity.findViewById<TextView?>(id) ?: return@forEach
            val active = id == activeId
            view.isSelected = active
            view.setTextColor(
                ContextCompat.getColor(
                    activity,
                    if (active) R.color.neon else R.color.muted
                )
            )
            view.setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
    }
}