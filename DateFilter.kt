package com.wifiusage

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate
import java.time.ZoneId
import kotlin.concurrent.thread

/** Pick a date range, then choose what to show for it. */
fun showDateFilter(a: Activity, netKey: String, appName: (Int) -> String) {
    val today = LocalDate.now()
    pickDate(a, "من تاريخ", today.withDayOfMonth(1), null) { from ->
        pickDate(a, "إلى تاريخ", today, from) { to ->
            val options = arrayOf("الإجمالي", "استهلاك كل يوم", "استهلاك كل تطبيق")
            val checked = booleanArrayOf(true, false, false)
            AlertDialog.Builder(a)
                .setTitle("عايز تعرض إيه؟")
                .setMultiChoiceItems(options, checked) { _, i, on -> checked[i] = on }
                .setPositiveButton("عرض") { _, _ -> showResult(a, netKey, from, to, checked, appName) }
                .setNegativeButton("إلغاء", null)
                .show()
        }
    }
}

private fun pickDate(a: Activity, title: String, initial: LocalDate, min: LocalDate?, onPick: (LocalDate) -> Unit) {
    val d = DatePickerDialog(a, { _, y, m, day -> onPick(LocalDate.of(y, m + 1, day)) },
        initial.year, initial.monthValue - 1, initial.dayOfMonth)
    fun ms(x: LocalDate) = x.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    d.datePicker.maxDate = System.currentTimeMillis()
    if (min != null) d.datePicker.minDate = ms(min)
    d.setMessage(title)
    d.show()
}

private fun showResult(
    a: Activity, netKey: String, from: LocalDate, to: LocalDate,
    show: BooleanArray, appName: (Int) -> String
) {
    if (show.none { it }) return
    val tv = TextView(a).apply {
        text = "جاري الحساب…"
        textSize = 14f
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        setTextIsSelectable(true)
        val pad = Ui.dp(a, 20)
        setPadding(pad, pad, pad, pad)
    }
    AlertDialog.Builder(a)
        .setTitle("${Format.fullDate(from)} → ${Format.fullDate(to)}")
        .setView(ScrollView(a).apply { addView(tv) })
        .setPositiveButton("تمام", null)
        .show()

    thread {
        val sb = StringBuilder()
        if (show[0]) {
            sb.appendLine("الإجمالي: ${Format.bytes(Store.getTotalForPeriod(a, netKey, from, to))}")
            sb.appendLine()
        }
        if (show[1]) {
            sb.appendLine("— كل يوم —")
            val days = Store.getDailyTotals(a, netKey, from, to).filterValues { it > 0L }.toSortedMap()
            if (days.isEmpty()) sb.appendLine("مفيش بيانات")
            for ((d, v) in days) sb.appendLine("${Format.fullDate(d)} : ${Format.bytes(v)}")
            sb.appendLine()
        }
        if (show[2]) {
            sb.appendLine("— كل تطبيق —")
            val apps = Store.getAppsForPeriod(a, netKey, from, to).entries
                .filter { it.value.total > 0L }
                .sortedByDescending { it.value.total }
            if (apps.isEmpty()) sb.appendLine("مفيش بيانات")
            for ((uid, v) in apps) sb.appendLine("${appName(uid)} : ${Format.bytes(v.total)}")
        }
        a.runOnUiThread { tv.text = sb.toString() }
    }
}
