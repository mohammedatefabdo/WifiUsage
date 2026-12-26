package com.wifiusage

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

class MainActivity : Activity() {
    private lateinit var box: LinearLayout
    private var selected: String? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 40, 40, 40) }
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        setContentView(ScrollView(this).apply { addView(box) })
        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(wanted.toTypedArray(), 1)
    }

    override fun onResume() { super.onResume(); render() }
    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) = render()

    @Deprecated("back")
    override fun onBackPressed() {
        if (selected != null) { selected = null; render() } else finish()
    }

    private fun text(s: String, size: Float = 16f, click: (() -> Unit)? = null) {
        box.addView(TextView(this).apply {
            text = s; textSize = size; setPadding(0, 16, 0, 16)
            if (click != null) setOnClickListener { click() }
        })
    }

    private fun button(s: String, click: () -> Unit) =
        box.addView(Button(this).apply { text = s; setOnClickListener { click() } })

    private fun hasUsageAccess(): Boolean {
        @Suppress("DEPRECATION")
        val mode = getSystemService(AppOpsManager::class.java)
            .checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun size(n: Long) =
        if (n >= 1L shl 30) "%.2f GB".format(n / (1L shl 30).toDouble())
        else "%.1f MB".format(n / (1L shl 20).toDouble())

    private fun cycleStart(day: Int, month: YearMonth) = month.atDay(minOf(day, month.lengthOfMonth()))

    private fun sum(net: JSONObject, from: LocalDate, to: LocalDate): Map<Int, Long> {
        val m = HashMap<Int, Long>()
        for (d in net.keys()) {
            val date = LocalDate.parse(d)
            if (date < from || date > to) continue
            val day = net.getJSONObject(d)
            for (u in day.keys()) m[u.toInt()] = (m[u.toInt()] ?: 0L) + day.getLong(u)
        }
        return m
    }

    private fun appName(uid: Int): String {
        val pkg = packageManager.getPackagesForUid(uid)?.firstOrNull() ?: return "النظام / أخرى ($uid)"
        return try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) { pkg }
    }

    private fun render() {
        box.removeAllViews()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            text("لازم تدي إذن الموقع (الدقيق) عشان نقرأ اسم الشبكة، وتشغل الـ GPS.")
            button("فتح إعدادات التطبيق") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            return
        }
        if (!hasUsageAccess()) {
            text("فعّل إذن \"الوصول لبيانات الاستخدام\" للتطبيق.")
            button("فتح الإعدادات") { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
            return
        }
        startForegroundService(Intent(this, TrackService::class.java))

        val all = Store.data(this)
        val name = selected
        val names = if (name != null) listOf(name) else all.keys().asSequence().toList()
        if (names.isEmpty()) text("لسه مفيش بيانات. استخدم الواي فاي شوية واضغط تحديث.")
        val today = LocalDate.now()
        for (n in names) {
            val net = all.getJSONObject(n)
            val day = Store.prefs(this).getInt("day_$n", 1)
            var month = YearMonth.from(today)
            if (today < cycleStart(day, month)) month = month.minusMonths(1)
            val start = cycleStart(day, month)
            val apps = sum(net, start, today)
            text(n, 24f) { selected = n; render() }
            text("النهارده: ${size(sum(net, today, today).values.sum())}\nالدورة الحالية (من $start): ${size(apps.values.sum())}") { selected = n; render() }
            if (name == null) continue

            val before = sum(net, cycleStart(day, month.minusMonths(1)), start.minusDays(1))
            text("الدورة اللي فاتت: ${size(before.values.sum())}")
            button("يوم تجديد الباقة: $day") {
                DatePickerDialog(this, { _, _, _, d ->
                    Store.prefs(this).edit().putInt("day_$n", d).apply(); render()
                }, today.year, today.monthValue - 1, day).show()
            }
            text("آخر 7 أيام", 20f)
            for (i in 0L..6L) {
                val d = today.minusDays(i)
                text("$d : ${size(sum(net, d, d).values.sum())}")
            }
            text("التطبيقات في الدورة الحالية", 20f)
            apps.entries.sortedByDescending { it.value }.take(20).forEach { text("${appName(it.key)} : ${size(it.value)}") }
        }
        button("تحديث") { render() }
        if (name != null) button("رجوع") { selected = null; render() }
    }
}
