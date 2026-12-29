package com.wifiusage

import android.Manifest
import android.app.*
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.*
import android.net.wifi.WifiManager
import android.os.*
import java.time.LocalDate
import java.time.ZoneId

class TrackService : Service() {
    companion object {
        const val CH_TRACK = "wifi_track"
        const val CH_ALERT = "wifi_alert"
        const val NOTIF_ID = 1
        @Volatile var currentConnectedSsid: String? = null
    }

    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler
    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeSsid: String? = null
    private var anchor = 0L
    private var lastTotals: Map<Int, RxTx>? = null
    private var lastNotifUpdate = 0L

    private val loop = object : Runnable {
        override fun run() {
            worker.post { tick() }
            mainHandler.postDelayed(this, 15_000L)
        }
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) { worker.post { tick() } }
        override fun onLost(n: Network) { worker.post { tick() } }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        workerThread = HandlerThread("wifi-usage-worker").apply { start() }
        worker = Handler(workerThread.looper)

        try {
            createChannels()
            val notif = buildNotification("جارٍ المتابعة…", "بيحسب استهلاك الواي فاي لكل شبكة", 0, false)
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                } catch (_: Throwable) {
                    startForeground(NOTIF_ID, notif)
                }
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Throwable) {
            stopSelf()
            return
        }

        try {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            getSystemService(ConnectivityManager::class.java)?.registerNetworkCallback(req, callback)
        } catch (_: Throwable) {
        }
        mainHandler.post(loop)
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (::worker.isInitialized) worker.post { tick() }
        return START_STICKY
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        if (::worker.isInitialized) worker.removeCallbacksAndMessages(null)
        try {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
        } catch (_: Throwable) {
        }
        if (::workerThread.isInitialized) workerThread.quitSafely()
        super.onDestroy()
    }

    private fun createChannels() {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(CH_TRACK, "متابعة استهلاك الواي فاي", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CH_ALERT, "تنبيهات الباقة", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "تنبيه عند الاقتراب من حد باقة الواي فاي"
                }
            )
        } catch (_: Throwable) {
        }
    }

    private fun contentIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(title: String, text: String, progressPct: Int, showProgress: Boolean): Notification {
        val b = Notification.Builder(this, CH_TRACK)
            .setSmallIcon(R.drawable.ic_stat_wifi)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (showProgress) {
            b.setProgress(100, progressPct.coerceIn(0, 100), false)
        }
        return b.build()
    }

    private fun currentSsid(): String? {
        return try {
            @Suppress("DEPRECATION")
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            val raw = wm?.connectionInfo?.ssid?.trim('"')
            if (raw.isNullOrEmpty() || raw == "<unknown ssid>" || raw == "0x") null else raw
        } catch (_: Exception) {
            null
        }
    }

    private fun totalsSince(fromMs: Long): Map<Int, RxTx> {
        val map = HashMap<Int, RxTx>()
        val nsm = getSystemService(NetworkStatsManager::class.java) ?: return map
        @Suppress("DEPRECATION")
        val stats = nsm.querySummary(
            ConnectivityManager.TYPE_WIFI,
            null,
            fromMs,
            System.currentTimeMillis() + 86_400_000L
        )
        val b = NetworkStats.Bucket()
        while (stats.hasNextBucket()) {
            stats.getNextBucket(b)
            val prev = map[b.uid]
            if (prev == null) map[b.uid] = RxTx(b.rxBytes, b.txBytes)
            else map[b.uid] = RxTx(prev.rx + b.rxBytes, prev.tx + b.txBytes)
        }
        stats.close()
        return map
    }

    private fun tick() {
        try {
            val todayAnchor = LocalDate.now()
                .minusDays(1)
                .atStartOfDay(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()

            val prev = lastTotals
            val prevSsid = activeSsid
            val prevAnchor = anchor
            val newSsid = currentSsid()
            currentConnectedSsid = newSsid

            // Always diff against the SAME anchor to avoid losing/corrupting bytes on day rollover
            if (prev != null && prevSsid != null && prevAnchor > 0L) {
                val nowAtOldAnchor = totalsSince(prevAnchor)
                val delta = HashMap<Int, RxTx>()
                for ((uid, cur) in nowAtOldAnchor) {
                    val p = prev[uid]
                    val drx = (cur.rx - (p?.rx ?: 0L)).coerceAtLeast(0L)
                    val dtx = (cur.tx - (p?.tx ?: 0L)).coerceAtLeast(0L)
                    if (drx > 0L || dtx > 0L) delta[uid] = RxTx(drx, dtx)
                }
                if (delta.isNotEmpty()) {
                    Store.addRxTx(this, prevSsid, delta)
                }
                // Re-baseline cleanly for next tick
                if (todayAnchor != prevAnchor) {
                    anchor = todayAnchor
                    lastTotals = totalsSince(todayAnchor)
                } else {
                    lastTotals = nowAtOldAnchor
                }
            } else {
                anchor = todayAnchor
                lastTotals = totalsSince(todayAnchor)
            }

            activeSsid = newSsid
            updateNotificationAndAlerts(newSsid)
        } catch (_: Exception) {
            lastTotals = null
        }
    }

    private fun updateNotificationAndAlerts(ssid: String?) {
        val now = System.currentTimeMillis()
        if (now - lastNotifUpdate < 14_000L && lastNotifUpdate != 0L) return
        lastNotifUpdate = now

        val nm = getSystemService(NotificationManager::class.java) ?: return
        val netKey = ssid ?: Store.SYSTEM_KEY
        val display = if (ssid != null) Store.alias(this, ssid) else "غير متصل بواي فاي"
        val today = LocalDate.now()
        val cycle = Format.cycleInfo(Store.renewalDay(this, netKey), today)

        val todayBytes = Store.getEffectiveTodayTotal(this, netKey, cycle, today)
        val cycleBytes = Store.getEffectiveCycleTotal(this, netKey, cycle, today)
        val quotaGb = Store.quotaGb(this, netKey)
        val quotaBytes = (quotaGb * 1024.0 * 1024.0 * 1024.0).toLong()
        val pct = if (quotaBytes > 0L) ((cycleBytes * 100.0) / quotaBytes).toInt() else 0

        val title = if (ssid != null) "$display · النهارده ${Format.bytesPlain(todayBytes)}" else "استهلاك الواي فاي"
        val body = if (quotaBytes > 0L) {
            "الدورة: ${Format.bytesPlain(cycleBytes)} / ${Format.gbValue(quotaGb)} ($pct%) · متبقي ${cycle.daysLeft} يوم"
        } else {
            "الدورة الحالية: ${Format.bytesPlain(cycleBytes)}"
        }
        nm.notify(NOTIF_ID, buildNotification(title, body, pct, quotaBytes > 0L))

        // Smart quota alerts (once per cycle at 80% and 95%)
        if (Store.alertsEnabled(this) && quotaBytes > 0L && ssid != null) {
            for (threshold in listOf(95, 80)) {
                if (pct >= threshold && !Store.wasAlertSent(this, netKey, cycle.start, threshold)) {
                    Store.markAlertSent(this, netKey, cycle.start, threshold)
                    val alertTitle = if (threshold >= 95) "تحذير! قربت تخلص باقة $display" else "تنبيه باقة $display ($threshold%)"
                    val alertBody = "استهلكت ${Format.bytesPlain(cycleBytes)} من ${Format.gbValue(quotaGb)} ومتبقي ${cycle.daysLeft} يوم على التجديد."
                    val alert = Notification.Builder(this, CH_ALERT)
                        .setSmallIcon(R.drawable.ic_stat_wifi)
                        .setContentTitle(alertTitle)
                        .setContentText(alertBody)
                        .setContentIntent(contentIntent())
                        .setAutoCancel(true)
                        .build()
                    nm.notify(100 + threshold, alert)
                    break
                }
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        val hasLoc = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        @Suppress("DEPRECATION")
        val mode = context.getSystemService(AppOpsManager::class.java)
            ?.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        if (!hasLoc || mode != AppOpsManager.MODE_ALLOWED) return
        try {
            context.startForegroundService(Intent(context, TrackService::class.java))
        } catch (_: Exception) {
        }
    }
}
