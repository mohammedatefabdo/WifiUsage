package com.wifiusage

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

data class RxTx(val rx: Long, val tx: Long) {
    val total: Long get() = rx + tx
}

data class AppUsageEntry(val uid: Int, val rx: Long, val tx: Long) {
    val total: Long get() = rx + tx
}

object Store {
    const val SYSTEM_KEY = "__SYSTEM__"

    fun prefs(c: Context): SharedPreferences =
        c.getSharedPreferences("s", Context.MODE_PRIVATE)

    @Synchronized
    fun data(c: Context): JSONObject =
        runCatching { JSONObject(prefs(c).getString("data", "{}") ?: "{}") }.getOrDefault(JSONObject())

    @Synchronized
    fun rxtxData(c: Context): JSONObject =
        runCatching { JSONObject(prefs(c).getString("rxtx", "{}") ?: "{}") }.getOrDefault(JSONObject())

    @Synchronized
    fun addRxTx(c: Context, ssid: String, usage: Map<Int, RxTx>) {
        if (usage.isEmpty()) return
        val today = LocalDate.now().toString()

        val all = data(c)
        val net = all.optJSONObject(ssid) ?: JSONObject().also { all.put(ssid, it) }
        val day = net.optJSONObject(today) ?: JSONObject().also { net.put(today, it) }

        val allRt = rxtxData(c)
        val netRt = allRt.optJSONObject(ssid) ?: JSONObject().also { allRt.put(ssid, it) }
        val dayRt = netRt.optJSONObject(today) ?: JSONObject().also { netRt.put(today, it) }

        var changed = false
        for ((uid, v) in usage) {
            if (v.rx <= 0L && v.tx <= 0L) continue
            val key = uid.toString()
            day.put(key, day.optLong(key) + v.total)
            val prevArr = dayRt.optJSONArray(key)
            val prx = prevArr?.optLong(0) ?: 0L
            val ptx = prevArr?.optLong(1) ?: 0L
            val arr = JSONArray().put(prx + v.rx.coerceAtLeast(0L)).put(ptx + v.tx.coerceAtLeast(0L))
            dayRt.put(key, arr)
            changed = true
        }
        if (changed) {
            prefs(c).edit()
                .putString("data", all.toString())
                .putString("rxtx", allRt.toString())
                .apply()
        }
    }

    fun networks(c: Context): List<String> = data(c).keys().asSequence().toList().sorted()

    fun activeNet(c: Context): String = prefs(c).getString("active_net", SYSTEM_KEY) ?: SYSTEM_KEY

    fun setActiveNet(c: Context, key: String) {
        prefs(c).edit().putString("active_net", key).apply()
    }

    fun renewalDay(c: Context, key: String): Int =
        prefs(c).getInt("day_$key", 1).coerceIn(1, 31)

    fun setRenewalDay(c: Context, key: String, day: Int) {
        prefs(c).edit().putInt("day_$key", day.coerceIn(1, 31)).apply()
    }

    fun quotaGb(c: Context, key: String): Double =
        prefs(c).getFloat("quota_$key", 140f).toDouble()

    fun setQuotaGb(c: Context, key: String, gb: Double) {
        prefs(c).edit().putFloat("quota_$key", gb.coerceAtLeast(0.0).toFloat()).apply()
    }

    fun alias(c: Context, key: String): String {
        if (key == SYSTEM_KEY) return "إجمالي الواي فاي"
        return prefs(c).getString("alias_$key", null)?.takeIf { it.isNotBlank() } ?: key
    }

    fun setAlias(c: Context, key: String, name: String) {
        prefs(c).edit().putString("alias_$key", name.trim()).apply()
    }

    fun alertsEnabled(c: Context): Boolean = prefs(c).getBoolean("alerts_enabled", true)

    fun setAlertsEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("alerts_enabled", enabled).apply()
    }

    fun themeMode(c: Context): String = prefs(c).getString("theme_mode", "system") ?: "system"

    fun setThemeMode(c: Context, mode: String) {
        prefs(c).edit().putString("theme_mode", mode).apply()
    }

    fun alertSentKey(key: String, cycleStart: LocalDate, pct: Int): String =
        "alert_${key}_${cycleStart}_$pct"

    fun wasAlertSent(c: Context, key: String, cycleStart: LocalDate, pct: Int): Boolean =
        prefs(c).getBoolean(alertSentKey(key, cycleStart, pct), false)

    fun markAlertSent(c: Context, key: String, cycleStart: LocalDate, pct: Int) {
        prefs(c).edit().putBoolean(alertSentKey(key, cycleStart, pct), true).apply()
    }

    /** Restart this network's cycle counter from now, without deleting history. */
    fun resetCycle(c: Context, key: String) {
        val today = LocalDate.now()
        val base = JSONObject()
        for ((uid, v) in getAppsForPeriod(c, key, today, today)) {
            base.put(uid.toString(), JSONArray().put(v.rx).put(v.tx))
        }
        val edit = prefs(c).edit()
            .putString("reset_date_$key", today.toString())
            .putString("reset_base_$key", base.toString())
            .putInt("day_$key", today.dayOfMonth)
        for (pct in listOf(80, 95)) edit.remove(alertSentKey(key, today, pct))
        edit.apply()
    }

    /** Per-app usage of the current cycle, honoring a manual reset. */
    fun getCycleApps(c: Context, key: String, cycle: CycleInfo): Map<Int, RxTx> {
        val today = LocalDate.now()
        val apps = getAppsForPeriod(c, key, cycle.start, today)
        val resetDate = prefs(c).getString("reset_date_$key", null)
        if (resetDate != cycle.start.toString()) return apps
        val base = runCatching { JSONObject(prefs(c).getString("reset_base_$key", "{}") ?: "{}") }
            .getOrDefault(JSONObject())
        return apps.mapValues { (uid, v) ->
            val b = base.optJSONArray(uid.toString())
            RxTx(
                (v.rx - (b?.optLong(0) ?: 0L)).coerceAtLeast(0L),
                (v.tx - (b?.optLong(1) ?: 0L)).coerceAtLeast(0L)
            )
        }
    }

    fun getCycleTotal(c: Context, key: String, cycle: CycleInfo): Long =
        if (prefs(c).getString("reset_date_$key", null) == cycle.start.toString())
            getCycleApps(c, key, cycle).values.sumOf { it.total }
        else getTotalForPeriod(c, key, cycle.start, LocalDate.now())

    fun clearNetwork(c: Context, ssid: String) {
        prefs(c).edit().remove("reset_date_$ssid").remove("reset_base_$ssid").apply()
        val all = data(c)
        all.remove(ssid)
        val rt = rxtxData(c)
        rt.remove(ssid)
        prefs(c).edit().putString("data", all.toString()).putString("rxtx", rt.toString()).apply()
        if (activeNet(c) == ssid) setActiveNet(c, SYSTEM_KEY)
    }

    fun clearAllData(c: Context) {
        prefs(c).edit().remove("data").remove("rxtx").apply()
    }

    /** Sum per-UID usage for a tracked SSID across [from, to]. */
    fun sumTrackedApps(c: Context, ssid: String, from: LocalDate, to: LocalDate): Map<Int, RxTx> {
        val net = data(c).optJSONObject(ssid) ?: return emptyMap()
        val netRt = rxtxData(c).optJSONObject(ssid)
        val out = HashMap<Int, RxTx>()
        for (d in net.keys()) {
            val date = runCatching { LocalDate.parse(d) }.getOrNull() ?: continue
            if (date < from || date > to) continue
            val day = net.optJSONObject(d) ?: continue
            val dayRt = netRt?.optJSONObject(d)
            for (u in day.keys()) {
                val uid = u.toIntOrNull() ?: continue
                val total = day.optLong(u)
                val rtArr = dayRt?.optJSONArray(u)
                val rx = rtArr?.optLong(0) ?: total
                val tx = rtArr?.optLong(1) ?: 0L
                val prev = out[uid]
                if (prev == null) out[uid] = RxTx(rx, tx)
                else out[uid] = RxTx(prev.rx + rx, prev.tx + tx)
            }
        }
        return out
    }

    /** Daily totals for a tracked SSID across [from, to]. */
    fun trackedDailyTotals(c: Context, ssid: String, from: LocalDate, to: LocalDate): Map<LocalDate, Long> {
        val net = data(c).optJSONObject(ssid) ?: return emptyMap()
        val out = HashMap<LocalDate, Long>()
        for (d in net.keys()) {
            val date = runCatching { LocalDate.parse(d) }.getOrNull() ?: continue
            if (date < from || date > to) continue
            val day = net.optJSONObject(d) ?: continue
            var s = 0L
            for (u in day.keys()) s += day.optLong(u)
            out[date] = s
        }
        return out
    }

    /** Queries Android's OS-level Wi-Fi stats for instant historical totals & per-app rx/tx. */
    fun querySystemApps(c: Context, from: LocalDate, to: LocalDate): Map<Int, RxTx> {
        val zone = ZoneId.systemDefault()
        val startMs = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val endMs = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val out = HashMap<Int, RxTx>()
        try {
            val nsm = c.getSystemService(NetworkStatsManager::class.java) ?: return out
            @Suppress("DEPRECATION")
            val stats = nsm.querySummary(ConnectivityManager.TYPE_WIFI, null, startMs, endMs)
            val b = NetworkStats.Bucket()
            while (stats.hasNextBucket()) {
                stats.getNextBucket(b)
                val prev = out[b.uid]
                if (prev == null) out[b.uid] = RxTx(b.rxBytes, b.txBytes)
                else out[b.uid] = RxTx(prev.rx + b.rxBytes, prev.tx + b.txBytes)
            }
            stats.close()
        } catch (_: Exception) {
        }
        return out
    }

    fun querySystemTotal(c: Context, from: LocalDate, to: LocalDate): Long {
        val zone = ZoneId.systemDefault()
        val startMs = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val endMs = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return try {
            val nsm = c.getSystemService(NetworkStatsManager::class.java) ?: return 0L
            @Suppress("DEPRECATION")
            val b = nsm.querySummaryForDevice(ConnectivityManager.TYPE_WIFI, null, startMs, endMs)
            b.rxBytes + b.txBytes
        } catch (_: Exception) {
            0L
        }
    }

    fun querySystemDailyTotals(c: Context, from: LocalDate, to: LocalDate): Map<LocalDate, Long> {
        val out = HashMap<LocalDate, Long>()
        var d = from
        while (!d.isAfter(to)) {
            out[d] = querySystemTotal(c, d, d)
            d = d.plusDays(1)
        }
        return out
    }

    fun getAppsForPeriod(c: Context, netKey: String, from: LocalDate, to: LocalDate): Map<Int, RxTx> {
        return if (netKey == SYSTEM_KEY) querySystemApps(c, from, to)
        else sumTrackedApps(c, netKey, from, to)
    }

    fun getDailyTotals(c: Context, netKey: String, from: LocalDate, to: LocalDate): Map<LocalDate, Long> {
        return if (netKey == SYSTEM_KEY) querySystemDailyTotals(c, from, to)
        else trackedDailyTotals(c, netKey, from, to)
    }

    fun getTotalForPeriod(c: Context, netKey: String, from: LocalDate, to: LocalDate): Long {
        return if (netKey == SYSTEM_KEY) querySystemTotal(c, from, to)
        else sumTrackedApps(c, netKey, from, to).values.sumOf { it.total }
    }

    /** Export readable CSV report of current network cycle usage. */
    fun buildCsvReport(c: Context, netKey: String, appNameFn: (Int) -> String): String {
        val cycle = Format.cycleInfo(renewalDay(c, netKey))
        val apps = getCycleApps(c, netKey, cycle)
            .entries.sortedByDescending { it.value.total }
        val sb = StringBuilder()
        sb.appendLine("WifiUsage Report - ${alias(c, netKey)}")
        sb.appendLine("Cycle,${cycle.start},${cycle.end}")
        sb.appendLine("Quota GB,${quotaGb(c, netKey)}")
        sb.appendLine()
        sb.appendLine("App,UID,Download Bytes,Upload Bytes,Total Bytes,Total Formatted")
        for ((uid, rt) in apps) {
            val safeName = appNameFn(uid).replace(",", " ")
            sb.appendLine("$safeName,$uid,${rt.rx},${rt.tx},${rt.total},${Format.bytesPlain(rt.total)}")
        }
        return sb.toString()
    }
}
