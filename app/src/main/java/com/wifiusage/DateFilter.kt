package com.wifiusage

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.ZoneId
import kotlin.concurrent.thread

/** Remembered while the app is open, so a dashboard refresh keeps the choices. */
private object FilterState {
    var net: String? = null
    var from: LocalDate = LocalDate.now().withDayOfMonth(1)
    var to: LocalDate = LocalDate.now()
    val show = booleanArrayOf(true, false, false)
    var result: String = ""
    var request = 0
}

/** Date-range + network filter card shown directly on the home page. */
fun dateFilterCard(
    a: Activity, p: Palette, defaultNet: String, appName: (Int) -> String
): View {
    val s = FilterState
    val keys = listOf(Store.SYSTEM_KEY) + Store.networks(a).filter { it != Store.SYSTEM_KEY }
    if (s.net == null || s.net !in keys) s.net = defaultNet

    val card = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        background = Ui.cardBg(a, p.card, 18f, p.border, 1f)
        val pad = Ui.dp(a, 14)
        setPadding(pad, pad, pad, pad)
    }
    val result = TextView(a).apply {
        text = s.result
        textSize = 14f
        setTextColor(p.textPrimary)
        setTextIsSelectable(true)
        visibility = if (s.result.isEmpty()) View.GONE else View.VISIBLE
    }
    // Any change of choices hides the old result, so it is never read as the new one.
    fun clearResult() {
        s.request++
        s.result = ""
        result.text = ""
        result.visibility = View.GONE
    }
    fun field(text: () -> String, onClick: (refresh: () -> Unit) -> Unit): TextView {
        val tv = Ui.label(a, text(), 13f, p.textPrimary, bold = true)
        tv.gravity = Gravity.CENTER
        tv.background = Ui.pillBg(a, p.card, p.border)
        tv.setPadding(Ui.dp(a, 10), Ui.dp(a, 10), Ui.dp(a, 10), Ui.dp(a, 10))
        tv.setOnClickListener { onClick { tv.text = text(); clearResult() } }
        return tv
    }

    card.addView(Ui.label(a, "فلتر الاستهلاك", 16f, p.textPrimary, bold = true), Ui.lpMatchWrap(bottomDp = 8, ctx = a))

    card.addView(field({ "الشبكة: ${Store.alias(a, s.net!!)} ▾" }) { refresh ->
        val names = keys.map { Store.alias(a, it) }.toTypedArray()
        AlertDialog.Builder(a)
            .setTitle("اختار الشبكة")
            .setSingleChoiceItems(names, keys.indexOf(s.net)) { d, i ->
                s.net = keys[i]; refresh(); d.dismiss()
            }
            .show()
    }, Ui.lpMatchWrap(bottomDp = 8, ctx = a))

    var refreshTo: () -> Unit = {}
    card.addView(field({ "من: ${Format.fullDate(s.from)}" }) { refresh ->
        pickDate(a, s.from) { d ->
            s.from = d
            if (s.to < d) s.to = d
            refresh(); refreshTo()
        }
    }, Ui.lpMatchWrap(bottomDp = 8, ctx = a))

    val toText = { "إلى: ${Format.fullDate(s.to)}" }
    val toField = field(toText) { refresh ->
        pickDate(a, s.to) { d ->
            s.to = maxOf(d, s.from)
            refresh()
        }
    }
    refreshTo = { toField.text = toText() }
    card.addView(toField, Ui.lpMatchWrap(bottomDp = 8, ctx = a))

    listOf("الإجمالي", "استهلاك كل يوم", "استهلاك كل تطبيق").forEachIndexed { i, title ->
        card.addView(CheckBox(a).apply {
            text = title
            setTextColor(p.textPrimary)
            isChecked = s.show[i]
            setOnCheckedChangeListener { _, on -> s.show[i] = on; clearResult() }
        })
    }

    card.addView(Ui.button(a, "عرض", p.primary, Color.WHITE, p, 12f, 0, 10, 12, 14f) {
        if (s.show.any { it }) {
            val id = ++s.request
            val net = s.net!!
            val from = s.from
            val to = s.to
            val show = s.show.copyOf()
            result.text = "جاري الحساب…"
            result.visibility = View.VISIBLE
            thread {
                val text = report(a, net, from, to, show, appName)
                a.runOnUiThread {
                    if (id == s.request) {
                        s.result = text
                        result.text = text
                    }
                }
            }
        }
    }, Ui.lpMatchWrap(topDp = 8, bottomDp = 8, ctx = a))

    card.addView(result)
    return card
}

private fun pickDate(a: Activity, initial: LocalDate, onPick: (LocalDate) -> Unit) {
    val d = DatePickerDialog(a, { _, y, m, day -> onPick(LocalDate.of(y, m + 1, day)) },
        initial.year, initial.monthValue - 1, initial.dayOfMonth)
    d.datePicker.maxDate = LocalDate.now().atTime(23, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    d.show()
}

private fun report(
    a: Activity, net: String, from: LocalDate, to: LocalDate,
    show: BooleanArray, appName: (Int) -> String
): String {
    val sb = StringBuilder()
    if (show[0]) sb.appendLine("الإجمالي: ${Format.bytes(Store.getTotalForPeriod(a, net, from, to))}")
    if (show[1]) {
        sb.appendLine().appendLine("— كل يوم —")
        val days = Store.getDailyTotals(a, net, from, to).filterValues { it > 0L }.toSortedMap()
        if (days.isEmpty()) sb.appendLine("مفيش بيانات")
        for ((d, v) in days) sb.appendLine("${Format.fullDate(d)} : ${Format.bytes(v)}")
    }
    if (show[2]) {
        sb.appendLine().appendLine("— كل تطبيق —")
        val apps = Store.getAppsForPeriod(a, net, from, to).entries
            .filter { it.value.total > 0L }
            .sortedByDescending { it.value.total }
        if (apps.isEmpty()) sb.appendLine("مفيش بيانات")
        for ((uid, v) in apps) sb.appendLine("${appName(uid)} : ${Format.bytes(v.total)}")
    }
    return sb.toString().trim()
}
