package com.wifiusage

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale

data class CycleInfo(
    val start: LocalDate,
    val end: LocalDate,
    val prevStart: LocalDate,
    val prevEnd: LocalDate,
    val daysElapsed: Long,
    val daysTotal: Long,
    val daysLeft: Long
)

object Format {
    private const val LRI = "\u2066"
    private const val PDI = "\u2069"

    /** Wraps Latin/numeric phrases with Unicode LTR isolates so Arabic RTL never scrambles order. */
    fun ltr(s: String): String = "$LRI$s$PDI"

    fun bytes(b: Long, isolate: Boolean = true): String {
        val v = b.coerceAtLeast(0L)
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        val raw = when {
            v >= gb * 100 -> String.format(Locale.US, "%.1f GB", v / gb)
            v >= gb -> String.format(Locale.US, "%.2f GB", v / gb)
            v >= mb * 100 -> String.format(Locale.US, "%.0f MB", v / mb)
            v >= mb -> String.format(Locale.US, "%.1f MB", v / mb)
            v >= kb -> String.format(Locale.US, "%.0f KB", v / kb)
            else -> "$v B"
        }
        return if (isolate) ltr(raw) else raw
    }

    fun bytesPlain(b: Long): String = bytes(b, isolate = false)

    fun speed(bytesPerSec: Long): String {
        val v = bytesPerSec.coerceAtLeast(0L)
        val kb = 1024.0
        val mb = kb * 1024.0
        val raw = when {
            v >= mb -> String.format(Locale.US, "%.2f MB/s", v / mb)
            v >= kb * 10 -> String.format(Locale.US, "%.0f KB/s", v / kb)
            v >= kb -> String.format(Locale.US, "%.1f KB/s", v / kb)
            else -> "$v B/s"
        }
        return ltr(raw)
    }

    fun gbValue(gb: Double): String {
        return if (gb % 1.0 == 0.0) ltr("${gb.toInt()} GB")
        else ltr(String.format(Locale.US, "%.1f GB", gb))
    }

    fun percent(p: Double): String = ltr(String.format(Locale.US, "%.1f%%", p.coerceIn(0.0, 999.0)))

    fun percentInt(p: Double): String = ltr("${p.toInt().coerceIn(0, 999)}%")

    fun shortDate(d: LocalDate): String = ltr(String.format(Locale.US, "%d/%d", d.dayOfMonth, d.monthValue))

    fun fullDate(d: LocalDate): String = ltr(d.toString())

    fun dayShortAr(d: LocalDate): String = when (d.dayOfWeek) {
        DayOfWeek.SATURDAY -> "سبت"
        DayOfWeek.SUNDAY -> "أحد"
        DayOfWeek.MONDAY -> "إثنين"
        DayOfWeek.TUESDAY -> "ثلاثاء"
        DayOfWeek.WEDNESDAY -> "أربعاء"
        DayOfWeek.THURSDAY -> "خميس"
        DayOfWeek.FRIDAY -> "جمعة"
        else -> ""
    }

    fun signalLabel(rssi: Int): Pair<String, Int> = when {
        rssi >= -55 -> "ممتاز" to 4
        rssi >= -67 -> "جيد جداً" to 3
        rssi >= -75 -> "متوسط" to 2
        rssi > -100 -> "ضعيف" to 1
        else -> "غير معروف" to 0
    }

    fun cycleStartFor(day: Int, month: YearMonth): LocalDate =
        month.atDay(minOf(day.coerceIn(1, 31), month.lengthOfMonth()))

    fun cycleInfo(renewalDay: Int, today: LocalDate = LocalDate.now()): CycleInfo {
        var curMonth = YearMonth.from(today)
        if (today < cycleStartFor(renewalDay, curMonth)) {
            curMonth = curMonth.minusMonths(1)
        }
        val start = cycleStartFor(renewalDay, curMonth)
        val nextStart = cycleStartFor(renewalDay, curMonth.plusMonths(1))
        val end = nextStart.minusDays(1)
        val prevStart = cycleStartFor(renewalDay, curMonth.minusMonths(1))
        val prevEnd = start.minusDays(1)
        val total = ChronoUnit.DAYS.between(start, nextStart).coerceAtLeast(1L)
        val elapsed = (ChronoUnit.DAYS.between(start, today) + 1L).coerceIn(1L, total)
        val left = ChronoUnit.DAYS.between(today, nextStart).coerceAtLeast(0L)
        return CycleInfo(start, end, prevStart, prevEnd, elapsed, total, left)
    }

    fun forecastText(usedBytes: Long, quotaBytes: Long, cycle: CycleInfo): Pair<String, Boolean> {
        if (quotaBytes <= 0L) return "حدد باقتك الشهرية لعرض التوقعات والمتبقي" to true
        if (usedBytes >= quotaBytes) return "تجاوزت حد الباقة بـ ${bytes(usedBytes - quotaBytes)}" to false
        val dailyAvg = usedBytes.toDouble() / cycle.daysElapsed.coerceAtLeast(1L)
        val remainingBytes = (quotaBytes - usedBytes).coerceAtLeast(0L)
        if (dailyAvg <= 0.0) {
            return "الاستهلاك منخفض جداً — متبقي ${bytes(remainingBytes)}" to true
        }
        val daysToExhaust = remainingBytes / dailyAvg
        return if (daysToExhaust < cycle.daysLeft) {
            val d = daysToExhaust.toInt().coerceAtLeast(0)
            if (d <= 0) "متوقع تخلص الباقة النهارده!" to false
            else "بمعدلك الحالي الباقة هتخلص خلال $d يوم (قبل التجديد)" to false
        } else {
            val projected = (dailyAvg * cycle.daysTotal).toLong()
            "معدلك ممتاز! الاستهلاك المتوقع للدورة ${bytes(projected)}" to true
        }
    }
}
