package com.wifiusage

import android.app.*
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.*
import android.net.*
import android.net.wifi.WifiManager
import android.os.*
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

class TrackService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var ssid: String? = null
    private var anchor = 0L
    private var last: Map<Int, Long>? = null
    private val loop = object : Runnable {
        override fun run() { tick(); handler.postDelayed(this, 15000) }
    }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) { handler.post { tick() } }
        override fun onLost(n: Network) { handler.post { tick() } }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("t", "المتابعة", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "t")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("بيحسب استهلاك الواي فاي").build())
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(req, callback)
        handler.post(loop)
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int) = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback)
        super.onDestroy()
    }

    private fun currentSsid(): String? {
        @Suppress("DEPRECATION")
        val s = applicationContext.getSystemService(WifiManager::class.java).connectionInfo?.ssid?.trim('"')
        return if (s.isNullOrEmpty() || s == "<unknown ssid>" || s == "0x") null else s
    }

    private fun totals(from: Long): Map<Int, Long> {
        val map = HashMap<Int, Long>()
        @Suppress("DEPRECATION")
        val stats = getSystemService(NetworkStatsManager::class.java)
            .querySummary(ConnectivityManager.TYPE_WIFI, null, from, System.currentTimeMillis() + 86_400_000)
        val b = NetworkStats.Bucket()
        while (stats.hasNextBucket()) {
            stats.getNextBucket(b)
            map[b.uid] = (map[b.uid] ?: 0L) + b.rxBytes + b.txBytes
        }
        stats.close()
        return map
    }

    private fun tick() {
        try {
            val newAnchor = LocalDate.now().minusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val prev = last
            val name = ssid
            if (prev != null && name != null) {
                val now = totals(anchor)
                Store.add(this, name, now.mapValues { it.value - (prev[it.key] ?: 0L) }.filterValues { it > 0 })
            }
            anchor = newAnchor
            last = totals(anchor)
            ssid = currentSsid()
        } catch (e: Exception) {
            last = null
        }
    }
}

object Store {
    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences("s", Context.MODE_PRIVATE)
    fun data(c: Context) = JSONObject(prefs(c).getString("data", "{}")!!)

    fun add(c: Context, ssid: String, usage: Map<Int, Long>) {
        val all = data(c)
        val net = all.optJSONObject(ssid) ?: JSONObject().also { all.put(ssid, it) }
        val today = LocalDate.now().toString()
        val day = net.optJSONObject(today) ?: JSONObject().also { net.put(today, it) }
        usage.forEach { (uid, v) -> day.put("$uid", day.optLong("$uid") + v) }
        prefs(c).edit().putString("data", all.toString()).apply()
    }
}
