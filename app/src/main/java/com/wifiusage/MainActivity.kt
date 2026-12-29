package com.wifiusage

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.*
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsetsController
import android.widget.*
import java.time.LocalDate
import java.util.concurrent.Executors

private data class AppMeta(val label: String, val pkg: String?, val icon: Drawable?)

private data class DashboardData(
    val netKey: String,
    val displayName: String,
    val connectedSsid: String?,
    val isSystem: Boolean,
    val todayBytes: Long,
    val weekBytes: Long,
    val cycleBytes: Long,
    val prevCycleBytes: Long,
    val quotaGb: Double,
    val cycle: CycleInfo,
    val resetTsMs: Long,
    val filterFrom: LocalDate,
    val filterTo: LocalDate,
    val filterTotalBytes: Long,
    val filterBars: List<BarPoint>,
    val chart7: List<BarPoint>,
    val chart30: List<BarPoint>,
    val topApps: List<AppUsageEntry>
)

private data class NetworkSummary(
    val key: String,
    val displayName: String,
    val todayBytes: Long,
    val cycleBytes: Long,
    val quotaGb: Double,
    val renewalDay: Int,
    val isSystem: Boolean
)

class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())
    private val appMetaCache = HashMap<Int, AppMeta>()

    private lateinit var rootLayout: LinearLayout
    private lateinit var contentContainer: FrameLayout
    private lateinit var navBar: LinearLayout
    private lateinit var p: Palette

    private var currentTab = 0 // 0=Home, 1=Apps, 2=Networks, 3=Settings
    private var chartRange = 7 // 7 or 30
    private var appsPeriod = "cycle" // today, week, cycle, prev
    private var appsSortByName = false
    private var appsSearch = ""

    // Live views on Dashboard for flicker-free speed updates
    private var liveDownTv: TextView? = null
    private var liveUpTv: TextView? = null
    private var liveSignalTv: TextView? = null
    private var liveSignalBars: SignalBarsView? = null
    private var liveLinkTv: TextView? = null

    private var lastRxTotal = -1L
    private var lastTxTotal = -1L
    private var lastSpeedTime = 0L

    private val speedTicker = object : Runnable {
        override fun run() {
            if (currentTab == 0 && hasAllRequiredPermissions()) {
                updateLiveStrip()
            }
            uiHandler.postDelayed(this, 1500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installCrashHandler()
        super.onCreate(savedInstanceState)

        try {
            p = Ui.resolvePalette(this)
            rootLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setBackgroundColor(p.bg)
            }
            contentContainer = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
                )
            }
            navBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(p.navBg)
                elevation = Ui.dpf(this@MainActivity, 8f)
            }

            rootLayout.addView(contentContainer)
            rootLayout.addView(navBar)
            setContentView(rootLayout)
            window.decorView.post { applySystemBars() }

            val lastCrash = getSharedPreferences("crash", MODE_PRIVATE).getString("trace", null)
            if (lastCrash.isNullOrBlank()) {
                requestInitialRuntimePermissions()
            }
        } catch (t: Throwable) {
            showEmergencyError(t)
        }
    }

    private fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val trace = android.util.Log.getStackTraceString(throwable)
                getSharedPreferences("crash", MODE_PRIVATE).edit()
                    .putString("trace", trace.take(4000))
                    .commit()
            } catch (_: Throwable) {
            }
            prev?.uncaughtException(thread, throwable)
        }
    }

    private fun showEmergencyError(t: Throwable) {
        val trace = android.util.Log.getStackTraceString(t)
        showSavedCrashScreen(trace)
    }

    private fun showSavedCrashScreen(trace: String) {
        try {
            val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0B1220")) }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(48, 72, 48, 72)
            }
            box.addView(TextView(this).apply {
                text = "حدث خطأ غير متوقع"
                textSize = 20f
                setTextColor(Color.parseColor("#F87171"))
                typeface = Typeface.DEFAULT_BOLD
            })
            box.addView(TextView(this).apply {
                text = "انسخ الرسالة دي وابعتها عشان نصلحها فوراً:"
                textSize = 14f
                setTextColor(Color.parseColor("#CBD5E1"))
                setPadding(0, 12, 0, 20)
            })
            box.addView(TextView(this).apply {
                text = trace
                textSize = 11f
                setTextColor(Color.parseColor("#E2E8F0"))
                setTextIsSelectable(true)
                setBackgroundColor(Color.parseColor("#1E293B"))
                setPadding(24, 24, 24, 24)
            })
            box.addView(Button(this).apply {
                text = "نسخ تفاصيل الخطأ"
                setOnClickListener {
                    val cm = getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("WifiUsage Error", trace))
                    Toast.makeText(this@MainActivity, "تم النسخ", Toast.LENGTH_SHORT).show()
                }
            })
            box.addView(Button(this).apply {
                text = "مسح ومحاولة التشغيل تاني"
                setOnClickListener {
                    getSharedPreferences("crash", MODE_PRIVATE).edit().remove("trace").apply()
                    recreate()
                }
            })
            scroll.addView(box)
            setContentView(scroll)
        } catch (_: Throwable) {
        }
    }

    override fun onResume() {
        super.onResume()
        val lastCrash = getSharedPreferences("crash", MODE_PRIVATE).getString("trace", null)
        if (!lastCrash.isNullOrBlank()) {
            showSavedCrashScreen(lastCrash)
            return
        }
        refreshUi()
    }

    private fun refreshUi() {
        try {
            if (!::rootLayout.isInitialized) return
            p = Ui.resolvePalette(this)
            rootLayout.setBackgroundColor(p.bg)
            window.decorView.post { applySystemBars() }

            if (hasAllRequiredPermissions()) {
                ensureServiceRunning()
                navBar.visibility = View.VISIBLE
                renderNavBar()
                renderCurrentTab()
                lastRxTotal = -1L
                uiHandler.removeCallbacks(speedTicker)
                uiHandler.post(speedTicker)
            } else {
                navBar.visibility = View.GONE
                renderOnboarding()
            }
        } catch (t: Throwable) {
            showEmergencyError(t)
        }
    }

    override fun onPause() {
        uiHandler.removeCallbacks(speedTicker)
        super.onPause()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshUi()
    }

    @Deprecated("back")
    override fun onBackPressed() {
        if (::rootLayout.isInitialized && currentTab != 0 && hasAllRequiredPermissions()) {
            currentTab = 0
            renderNavBar()
            renderCurrentTab()
        } else {
            finish()
        }
    }

    private fun applySystemBars() {
        try {
            window.statusBarColor = p.bg
            window.navigationBarColor = p.navBg
            if (Build.VERSION.SDK_INT >= 30) {
                window.insetsController?.let { c ->
                    val flag = if (!p.isDark) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0
                    c.setSystemBarsAppearance(flag, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
                    val nFlag = if (!p.isDark) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0
                    c.setSystemBarsAppearance(nFlag, WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
                }
            } else {
                @Suppress("DEPRECATION")
                var vis = window.decorView.systemUiVisibility
                @Suppress("DEPRECATION")
                vis = if (!p.isDark) vis or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else vis and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = vis
            }
        } catch (_: Throwable) {
        }
    }

    private fun requestInitialRuntimePermissions() {
        try {
            val wanted = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
            val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        } catch (_: Throwable) {
        }
    }

    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasUsageAccess(): Boolean {
        @Suppress("DEPRECATION")
        val mode = getSystemService(AppOpsManager::class.java)
            ?.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun hasNotificationsPermission(): Boolean =
        Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun isGpsEnabled(): Boolean {
        val lm = getSystemService(LocationManager::class.java) ?: return false
        return try {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } catch (_: Exception) {
            false
        }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun hasAllRequiredPermissions(): Boolean = hasLocationPermission() && hasUsageAccess()

    private fun ensureServiceRunning() {
        try {
            startForegroundService(Intent(this, TrackService::class.java))
        } catch (_: Exception) {
        }
    }

    private fun getConnectedWifiSsid(): String? {
        return try {
            @Suppress("DEPRECATION")
            val info = applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
            val raw = info?.ssid?.trim('"')
            if (raw.isNullOrEmpty() || raw == "<unknown ssid>" || raw == "0x") null else raw
        } catch (_: Exception) {
            null
        }
    }

    private fun isWifiActive(): Boolean {
        return try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return false
            val net = cm.activeNetwork ?: return false
            cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun getAppMeta(uid: Int): AppMeta {
        appMetaCache[uid]?.let { return it }
        val meta = when (uid) {
            1000 -> AppMeta("نظام أندرويد", null, null)
            0 -> AppMeta("النواة (Root)", null, null)
            -4 -> AppMeta("تطبيقات محذوفة", null, null)
            -5 -> AppMeta("نقطة الاتصال (Hotspot)", null, null)
            else -> {
                val pkg = packageManager.getPackagesForUid(uid)?.firstOrNull()
                if (pkg == null) {
                    AppMeta("تطبيق نظام (${uid})", null, null)
                } else {
                    try {
                        val ai = packageManager.getApplicationInfo(pkg, 0)
                        val label = packageManager.getApplicationLabel(ai).toString()
                        val icon = packageManager.getApplicationIcon(ai)
                        AppMeta(label, pkg, icon)
                    } catch (_: Exception) {
                        AppMeta(pkg, pkg, null)
                    }
                }
            }
        }
        appMetaCache[uid] = meta
        return meta
    }

    private fun makeScrollPage(padBottomDp: Int = 20): Pair<ScrollView, LinearLayout> {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(Ui.dp(this@MainActivity, 16), Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 16), Ui.dp(this@MainActivity, padBottomDp))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            setBackgroundColor(p.bg)
            addView(body)
        }
        return scroll to body
    }

    private fun card(padDp: Int = 16, radiusDp: Float = 20f, color: Int = p.card): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.cardBg(this@MainActivity, color, radiusDp, p.border, 1f)
            setPadding(Ui.dp(this@MainActivity, padDp), Ui.dp(this@MainActivity, padDp), Ui.dp(this@MainActivity, padDp), Ui.dp(this@MainActivity, padDp))
        }
    }

    private fun renderNavBar() {
        navBar.removeAllViews()
        navBar.setBackgroundColor(p.navBg)
        val dividerWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        dividerWrapper.addView(View(this).apply {
            setBackgroundColor(p.border)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 1))
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 10))
        }

        val tabs = listOf(
            Triple(NavIconView.HOME, "الرئيسية", 0),
            Triple(NavIconView.APPS, "التطبيقات", 1),
            Triple(NavIconView.NETWORKS, "الشبكات", 2),
            Triple(NavIconView.SETTINGS, "الإعدادات", 3)
        )
        for ((iconKind, label, idx) in tabs) {
            val active = currentTab == idx
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    if (currentTab != idx) {
                        currentTab = idx
                        renderNavBar()
                        renderCurrentTab()
                    }
                }
            }
            val pill = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 56), Ui.dp(this@MainActivity, 30))
                if (active) background = Ui.pillBg(this@MainActivity, p.navPill)
            }
            val icon = NavIconView(this, iconKind).apply {
                setTint(if (active) p.primary else p.textSecondary)
                layoutParams = FrameLayout.LayoutParams(Ui.dp(this@MainActivity, 21), Ui.dp(this@MainActivity, 21), Gravity.CENTER)
            }
            pill.addView(icon)
            item.addView(pill)
            item.addView(Ui.vSpace(this, 3))
            item.addView(Ui.label(this, label, 11.5f, if (active) p.primary else p.textSecondary, bold = active))
            row.addView(item)
        }
        dividerWrapper.addView(row)
        navBar.addView(dividerWrapper)
    }

    private fun renderCurrentTab() {
        liveDownTv = null; liveUpTv = null; liveSignalTv = null; liveSignalBars = null; liveLinkTv = null
        when (currentTab) {
            0 -> renderDashboard()
            1 -> renderAppsTab()
            2 -> renderNetworksTab()
            3 -> renderSettingsTab()
        }
    }

    private fun setContent(view: View) {
        contentContainer.removeAllViews()
        contentContainer.addView(view)
    }

    // =========================================================================
    // ONBOARDING / PERMISSIONS SCREEN
    // =========================================================================
    private fun renderOnboarding() {
        val (scroll, body) = makeScrollPage(28)

        // Hero brand card
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.heroGradient(this@MainActivity, 26f)
            setPadding(Ui.dp(this@MainActivity, 24), Ui.dp(this@MainActivity, 28), Ui.dp(this@MainActivity, 24), Ui.dp(this@MainActivity, 26))
        }
        hero.addView(FrameLayout(this).apply {
            background = Ui.heroGradient(this@MainActivity, 999f)
            elevation = Ui.dpf(this@MainActivity, 6f)
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 76), Ui.dp(this@MainActivity, 76))
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_launcher_foreground)
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            })
        })
        hero.addView(Ui.vSpace(this, 14))
        hero.addView(Ui.label(this, "استهلاك الواي فاي", 24f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
        })
        hero.addView(Ui.vSpace(this, 6))
        hero.addView(Ui.label(this, "تابع باقتك، سرعة الإنترنت، وأكثر التطبيقات استهلاكاً بكل سهولة.", 14f, Color.parseColor("#E0F2FE")).apply {
            gravity = Gravity.CENTER
        })
        body.addView(hero, Ui.lpMatchWrap(topDp = 12, bottomDp = 18, ctx = this))

        body.addView(Ui.label(this, "خطوات التشغيل المطلوبة", 16f, p.textPrimary, bold = true))
        body.addView(Ui.vSpace(this, 10))

        body.addView(permissionCard(
            title = "1. إذن الموقع الدقيق (GPS)",
            desc = "ضروري لقراءة اسم شبكة الواي فاي المتصل بها (متطلب من نظام أندرويد).",
            granted = hasLocationPermission(),
            actionText = "منح الإذن"
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                1
            )
        }, Ui.lpMatchWrap(bottomDp = 12, ctx = this))

        body.addView(permissionCard(
            title = "2. الوصول لبيانات الاستخدام",
            desc = "لحساب استهلاك كل تطبيق من الواي فاي والبيانات التاريخية للباقة.",
            granted = hasUsageAccess(),
            actionText = "فتح الإعدادات"
        ) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }, Ui.lpMatchWrap(bottomDp = 12, ctx = this))

        if (!hasUsageAccess()) {
            val tip = card(14, 18f, p.warningSoft).apply {
                background = Ui.cardBg(this@MainActivity, p.warningSoft, 18f, p.warning, 1f)
            }
            tip.addView(Ui.label(this, "ملاحظة لأجهزة أندرويد 13+ وسامسونج", 13.5f, p.textPrimary, bold = true))
            tip.addView(Ui.vSpace(this, 4))
            tip.addView(Ui.label(
                this,
                "لو ظهرت لك رسالة App was denied access: افتح معلومات التطبيق بالزر اللي تحت ← الثلاث نقط (⋮) أعلى اليمين ← Allow restricted settings ← بعدها ارجع فعّل الإذن.",
                12.5f, p.textSecondary
            ))
            tip.addView(Ui.vSpace(this, 10))
            tip.addView(Ui.button(this, "فتح معلومات التطبيق (App info)", p.card, p.textPrimary, p, 12f, p.border, 10, 14, 13f) {
                openAppInfo()
            })
            body.addView(tip, Ui.lpMatchWrap(bottomDp = 12, ctx = this))
        }

        if (Build.VERSION.SDK_INT >= 33) {
            body.addView(permissionCard(
                title = "3. إذن الإشعارات (اختياري)",
                desc = "لعرض عدّاد الاستهلاك المباشر وإرسال تنبيهات عند وصول الباقة إلى 80% و 95%.",
                granted = hasNotificationsPermission(),
                actionText = "تفعيل"
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            }, Ui.lpMatchWrap(bottomDp = 12, ctx = this))
        }

        setContent(scroll)
    }

    private fun permissionCard(title: String, desc: String, granted: Boolean, actionText: String, onClick: () -> Unit): LinearLayout {
        val c = card(16, 18f)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(Ui.label(this, title, 15f, p.textPrimary, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val badgeText = if (granted) "مفعّل ✓" else "مطلوب"
        val badgeBg = if (granted) p.successSoft else p.dangerSoft
        val badgeFg = if (granted) p.success else p.danger
        top.addView(Ui.label(this, badgeText, 12f, badgeFg, bold = true).apply {
            background = Ui.pillBg(this@MainActivity, badgeBg)
            setPadding(Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 4), Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 4))
        })
        c.addView(top)
        c.addView(Ui.vSpace(this, 6))
        c.addView(Ui.label(this, desc, 13f, p.textSecondary))
        if (!granted) {
            c.addView(Ui.vSpace(this, 12))
            c.addView(Ui.gradientButton(this, actionText, p, 12f, 10, onClick))
        }
        return c
    }

    // =========================================================================
    // TAB 0: DASHBOARD
    // =========================================================================
    private fun renderDashboard() {
        val (scroll, body) = makeScrollPage(20)
        // Header skeleton
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(Ui.label(this, "استهلاك الواي فاي", 22f, p.textPrimary, bold = true))
        titleCol.addView(Ui.label(this, "جاري تحديث البيانات…", 12.5f, p.textSecondary))
        header.addView(titleCol)

        header.addView(Ui.button(this, if (p.isDark) "☀" else "☾", p.card, p.textPrimary, p, 999f, p.border, 8, 12, 16f) {
            val next = if (p.isDark) "light" else "dark"
            Store.setThemeMode(this, next)
            recreate()
        })
        header.addView(Ui.hSpace(this, 8))
        header.addView(Ui.button(this, "↻", p.card, p.primary, p, 999f, p.border, 8, 13, 17f) {
            renderDashboard()
        })
        body.addView(header, Ui.lpMatchWrap(bottomDp = 14, ctx = this))

        val loading = card(24, 22f).apply { gravity = Gravity.CENTER }
        loading.addView(ProgressBar(this).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(p.primary)
        })
        body.addView(loading)
        setContent(scroll)

        io.execute {
            val data = loadDashboardData()
            uiHandler.post {
                if (isFinishing || isDestroyed || currentTab != 0) return@post
                populateDashboard(body, data)
            }
        }
    }

    private fun loadDashboardData(): DashboardData {
        val today = LocalDate.now()
        val connected = getConnectedWifiSsid()
        val storedKey = Store.activeNet(this)
        val tracked = Store.networks(this)
        val netKey = when {
            storedKey == Store.SYSTEM_KEY -> Store.SYSTEM_KEY
            tracked.contains(storedKey) -> storedKey
            else -> Store.SYSTEM_KEY
        }
        val isSys = netKey == Store.SYSTEM_KEY
        val rDay = Store.renewalDay(this, netKey)
        val cycle = Format.cycleInfo(rDay, today)
        val quotaGb = Store.quotaGb(this, netKey)

        val todayBytes = Store.getEffectiveTodayTotal(this, netKey, cycle, today)
        val weekStart = today.minusDays(6)
        val monthStart = today.minusDays(29)
        val daily30Map = Store.getDailyTotals(this, netKey, monthStart, today)

        val chart30 = (0L..29L).map { offset ->
            val d = monthStart.plusDays(offset)
            BarPoint(d, "${d.dayOfMonth}", daily30Map[d] ?: 0L)
        }
        val chart7 = (0L..6L).map { offset ->
            val d = weekStart.plusDays(offset)
            BarPoint(d, Format.dayShortAr(d), daily30Map[d] ?: 0L)
        }
        val weekBytes = chart7.sumOf { it.value }
        val cycleBytes = Store.getEffectiveCycleTotal(this, netKey, cycle, today)
        val prevCycleBytes = Store.getTotalForPeriod(this, netKey, cycle.prevStart, cycle.prevEnd)
        val resetTsMs = Store.resetTimestampMs(this, netKey, cycle)

        val fFrom = Store.filterFrom(this)
        val fTo = Store.filterTo(this)
        val filterStart = if (fFrom.isAfter(fTo)) fTo else fFrom
        val filterEnd = if (fFrom.isAfter(fTo)) fFrom else fTo
        val filterSpanDays = java.time.temporal.ChronoUnit.DAYS.between(filterStart, filterEnd) + 1L
        val filterTotalBytes = Store.getTotalForPeriod(this, netKey, filterStart, filterEnd)
        val filterBars = if (filterSpanDays in 1L..62L) {
            val map = if (!filterStart.isBefore(monthStart) && !filterEnd.isAfter(today)) {
                daily30Map
            } else {
                Store.getDailyTotals(this, netKey, filterStart, filterEnd)
            }
            (0L until filterSpanDays).map { off ->
                val day = filterStart.plusDays(off)
                val lbl = if (filterSpanDays <= 7L) Format.dayShortAr(day) else "${day.dayOfMonth}"
                BarPoint(day, lbl, map[day] ?: 0L)
            }
        } else {
            emptyList()
        }

        val topApps = Store.getEffectiveCycleApps(this, netKey, cycle, today)
            .entries
            .map { AppUsageEntry(it.key, it.value.rx, it.value.tx) }
            .filter { it.total > 0L }
            .sortedByDescending { it.total }
            .take(5)
        // Warm icon cache in background
        topApps.forEach { getAppMeta(it.uid) }

        return DashboardData(
            netKey = netKey,
            displayName = Store.alias(this, netKey),
            connectedSsid = connected,
            isSystem = isSys,
            todayBytes = todayBytes,
            weekBytes = weekBytes,
            cycleBytes = cycleBytes,
            prevCycleBytes = prevCycleBytes,
            quotaGb = quotaGb,
            cycle = cycle,
            resetTsMs = resetTsMs,
            filterFrom = filterStart,
            filterTo = filterEnd,
            filterTotalBytes = filterTotalBytes,
            filterBars = filterBars,
            chart7 = chart7,
            chart30 = chart30,
            topApps = topApps
        )
    }

    private fun populateDashboard(body: LinearLayout, d: DashboardData) {
        body.removeAllViews()

        // 1. Top Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(Ui.label(this, "استهلاك الواي فاي", 22f, p.textPrimary, bold = true))
        val subStatus = if (d.connectedSsid != null) {
            "متصل الآن بـ ${Format.ltr(d.connectedSsid)}"
        } else {
            "غير متصل بشبكة واي فاي"
        }
        titleCol.addView(Ui.label(this, subStatus, 12.5f, if (d.connectedSsid != null) p.success else p.textSecondary))
        header.addView(titleCol)

        header.addView(Ui.button(this, if (p.isDark) "☀" else "☾", p.card, p.textPrimary, p, 999f, p.border, 8, 12, 16f) {
            Store.setThemeMode(this, if (p.isDark) "light" else "dark")
            recreate()
        })
        header.addView(Ui.hSpace(this, 8))
        header.addView(Ui.button(this, "↻", p.card, p.primary, p, 999f, p.border, 8, 13, 17f) {
            renderDashboard()
        })
        body.addView(header, Ui.lpMatchWrap(bottomDp = 14, ctx = this))

        // 2. Hero Gradient Gauge Card
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.heroGradient(this@MainActivity, 26f)
            elevation = Ui.dpf(this@MainActivity, 4f)
            setPadding(Ui.dp(this@MainActivity, 18), Ui.dp(this@MainActivity, 18), Ui.dp(this@MainActivity, 18), Ui.dp(this@MainActivity, 18))
        }

        // Top badge row inside hero
        val heroTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val netPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.pillBg(this@MainActivity, Color.parseColor("#2BFFFFFF"))
            setPadding(Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 6), Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 6))
            setOnClickListener {
                currentTab = 2
                renderNavBar()
                renderCurrentTab()
            }
        }
        netPill.addView(LiveDotView(this, if (d.connectedSsid != null) Color.parseColor("#4ADE80") else Color.parseColor("#CBD5E1")).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 12))
        })
        netPill.addView(Ui.hSpace(this, 6))
        netPill.addView(Ui.label(this, Format.ltr(d.displayName), 13.5f, Color.WHITE, bold = true, maxLines = 1))
        netPill.addView(Ui.hSpace(this, 4))
        netPill.addView(Ui.label(this, "▾", 12f, Color.parseColor("#E0F2FE")))
        heroTop.addView(netPill)

        heroTop.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        val resetChip = Ui.label(this, "تصفير", 12f, Color.WHITE, bold = true).apply {
            background = Ui.pillBg(this@MainActivity, Color.parseColor("#2EFFFFFF"))
            setPadding(Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 6), Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 6))
            setOnClickListener { showResetCycleDialog(d.netKey) }
        }
        heroTop.addView(resetChip)
        heroTop.addView(Ui.hSpace(this, 6))

        val quotaChip = Ui.label(
            this,
            if (d.quotaGb > 0.0) "الباقة: ${Format.gbValue(d.quotaGb)}" else "تحديد الباقة",
            12f, Color.WHITE, bold = true
        ).apply {
            background = Ui.pillBg(this@MainActivity, Color.parseColor("#24FFFFFF"))
            setPadding(Ui.dp(this@MainActivity, 11), Ui.dp(this@MainActivity, 6), Ui.dp(this@MainActivity, 11), Ui.dp(this@MainActivity, 6))
            setOnClickListener { showNetworkConfigDialog(d.netKey) }
        }
        heroTop.addView(quotaChip)
        hero.addView(heroTop)

        if (d.resetTsMs > 0L) {
            hero.addView(Ui.vSpace(this, 8))
            val dtStr = formatTimestampShort(d.resetTsMs)
            val resetBadge = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = Ui.pillBg(this@MainActivity, Color.parseColor("#29FFFFFF"))
                setPadding(Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 5), Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 5))
                setOnClickListener {
                    confirmDialog("إلغاء التصفير؟", "العدّاد هيرجع يحسب إجمالي الدورة الكامل من يوم ${Format.shortDate(d.cycle.start)}.") {
                        Store.clearCycleReset(this@MainActivity, d.netKey)
                        renderDashboard()
                    }
                }
            }
            resetBadge.addView(Ui.label(this, "عدّاد مُصفّر منذ ${Format.ltr(dtStr)} · اضغط للإلغاء", 11f, Color.parseColor("#E0F2FE"), bold = true))
            hero.addView(resetBadge)
        }

        hero.addView(Ui.vSpace(this, 10))

        // Circular animated gauge
        val quotaBytes = (d.quotaGb * 1024.0 * 1024.0 * 1024.0).toLong()
        val progress = if (quotaBytes > 0L) (d.cycleBytes.toFloat() / quotaBytes.toFloat()).coerceIn(0f, 1f) else 0.0f
        val pct = if (quotaBytes > 0L) (d.cycleBytes * 100.0 / quotaBytes) else 0.0
        val gauge = CircularGaugeView(this).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 186), Ui.dp(this@MainActivity, 186)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        if (quotaBytes > 0L) {
            gauge.setState(
                progress = progress,
                main = Format.percentInt(pct),
                sub = Format.bytesPlain(d.cycleBytes),
                bottom = "من ${Format.gbValue(d.quotaGb)}"
            )
        } else {
            gauge.setState(
                progress = if (d.cycleBytes > 0L) 0.35f else 0f,
                main = Format.bytesPlain(d.cycleBytes),
                sub = "استهلاك الدورة",
                bottom = "اضغط لتحديد باقة"
            )
        }
        gauge.setOnClickListener { showNetworkConfigDialog(d.netKey) }
        hero.addView(gauge)

        hero.addView(Ui.vSpace(this, 12))

        // 3 mini metrics inside hero
        val remainingBytes = if (quotaBytes > 0L) (quotaBytes - d.cycleBytes).coerceAtLeast(0L) else 0L
        val dailyBudget = if (quotaBytes > 0L) remainingBytes / d.cycle.daysLeft.coerceAtLeast(1L) else 0L
        val metricsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        metricsRow.addView(heroMiniMetric("المتبقي", if (quotaBytes > 0L) Format.bytes(remainingBytes) else "—"), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        metricsRow.addView(Ui.hSpace(this, 8))
        metricsRow.addView(heroMiniMetric("باقي على التجديد", "${d.cycle.daysLeft} يوم"), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        metricsRow.addView(Ui.hSpace(this, 8))
        metricsRow.addView(heroMiniMetric("المتاح يومياً", if (quotaBytes > 0L) Format.bytes(dailyBudget) else "—"), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        hero.addView(metricsRow)

        hero.addView(Ui.vSpace(this, 10))
        val (forecast, isHealthy) = Format.forecastText(d.cycleBytes, quotaBytes, d.cycle)
        val forecastPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = Ui.pillBg(
                this@MainActivity,
                if (isHealthy) Color.parseColor("#2EFFFFFF") else Color.parseColor("#D9EF4444")
            )
            setPadding(Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 8))
        }
        forecastPill.addView(Ui.label(this, forecast, 12.2f, Color.WHITE, bold = !isHealthy).apply {
            gravity = Gravity.CENTER
        })
        hero.addView(forecastPill)
        body.addView(hero, Ui.lpMatchWrap(bottomDp = 14, ctx = this))

        // 3. Live Speed & Wi-Fi Signal Card
        val liveCard = card(14, 18f)
        val liveRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val downBox = liveMetricCol("التحميل ↓", "—", p.cyan)
        liveDownTv = downBox.second
        val upBox = liveMetricCol("الرفع ↑", "—", p.primary)
        liveUpTv = upBox.second

        val sigCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sigHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val bars = SignalBarsView(this, p.success, p.border).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 18), Ui.dp(this@MainActivity, 13))
        }
        liveSignalBars = bars
        sigHeader.addView(bars)
        sigHeader.addView(Ui.hSpace(this, 4))
        sigHeader.addView(Ui.label(this, "الإشارة", 11f, p.textSecondary))
        sigCol.addView(sigHeader)
        sigCol.addView(Ui.vSpace(this, 2))
        val sigTv = Ui.label(this, "—", 12.5f, p.textPrimary, bold = true)
        liveSignalTv = sigTv
        sigCol.addView(sigTv)

        val linkBox = liveMetricCol("الربط", "—", p.textPrimary)
        liveLinkTv = linkBox.second

        liveRow.addView(downBox.first, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        liveRow.addView(verticalDivider())
        liveRow.addView(upBox.first, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        liveRow.addView(verticalDivider())
        liveRow.addView(sigCol)
        liveRow.addView(verticalDivider())
        liveRow.addView(linkBox.first, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        liveCard.addView(liveRow)
        body.addView(liveCard, Ui.lpMatchWrap(bottomDp = 14, ctx = this))
        updateLiveStrip()

        // 4. Quick 2x2 Stat Cards
        val avg7 = d.weekBytes / 7L
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(statTile("النهارده", Format.bytes(d.todayBytes), "معدل 7 أيام: ${Format.bytes(avg7)}", p.cyan), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row1.addView(Ui.hSpace(this, 10))
        row1.addView(statTile("آخر 7 أيام", Format.bytes(d.weekBytes), "إجمالي الأسبوع", p.primary), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        body.addView(row1, Ui.lpMatchWrap(bottomDp = 10, ctx = this))

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val deltaNote = when {
            d.prevCycleBytes <= 0L -> "من ${Format.shortDate(d.cycle.start)} إلى ${Format.shortDate(d.cycle.end)}"
            d.cycleBytes > d.prevCycleBytes -> "أعلى بـ ${Format.bytes(d.cycleBytes - d.prevCycleBytes)}"
            else -> "أقل بـ ${Format.bytes(d.prevCycleBytes - d.cycleBytes)}"
        }
        row2.addView(statTile("الدورة الحالية", Format.bytes(d.cycleBytes), "اليوم ${d.cycle.daysElapsed} من ${d.cycle.daysTotal}", p.success), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row2.addView(Ui.hSpace(this, 10))
        row2.addView(statTile("الدورة اللي فاتت", Format.bytes(d.prevCycleBytes), deltaNote, p.warning), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        body.addView(row2, Ui.lpMatchWrap(bottomDp = 14, ctx = this))

        // 5. Interactive Bar Chart Card
        val chartCard = card(16, 20f)
        val chartHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val chartTitleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        chartTitleCol.addView(Ui.label(this, "الاستهلاك اليومي", 15.5f, p.textPrimary, bold = true))
        val selectedInfoTv = Ui.label(this, "اضغط على أي عمود لعرض تفاصيل اليوم", 11.5f, p.textSecondary)
        chartTitleCol.addView(selectedInfoTv)
        chartHeader.addView(chartTitleCol)

        val segWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Ui.pillBg(this@MainActivity, p.cardAlt)
            setPadding(Ui.dp(this@MainActivity, 3), Ui.dp(this@MainActivity, 3), Ui.dp(this@MainActivity, 3), Ui.dp(this@MainActivity, 3))
        }
        val chartView = BarChartView(this, p).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 195))
            onBarSelected = { pt ->
                selectedInfoTv.text = "${Format.dayShortAr(pt.date)} (${Format.shortDate(pt.date)}): ${Format.bytes(pt.value)}"
            }
        }
        fun makeSeg(label: String, days: Int): TextView {
            val active = chartRange == days
            return Ui.label(this, label, 11.5f, if (active) Color.WHITE else p.textSecondary, bold = active).apply {
                if (active) background = Ui.pillBg(this@MainActivity, p.primary)
                setPadding(Ui.dp(this@MainActivity, 11), Ui.dp(this@MainActivity, 5), Ui.dp(this@MainActivity, 11), Ui.dp(this@MainActivity, 5))
                setOnClickListener {
                    chartRange = days
                    populateDashboard(body, d)
                }
            }
        }
        segWrap.addView(makeSeg("7 أيام", 7))
        segWrap.addView(makeSeg("30 يوم", 30))
        chartHeader.addView(segWrap)
        chartCard.addView(chartHeader)
        chartCard.addView(Ui.vSpace(this, 8))

        val activeItems = if (chartRange == 7) d.chart7 else d.chart30
        val maxIdx = activeItems.indices.maxByOrNull { activeItems[it].value } ?: activeItems.lastIndex
        val initialIdx = if (activeItems.lastOrNull()?.value ?: 0L > 0L) activeItems.lastIndex else maxIdx
        chartView.setData(activeItems, selectIdx = initialIdx, animate = true)
        activeItems.getOrNull(initialIdx)?.let {
            selectedInfoTv.text = "${Format.dayShortAr(it.date)} (${Format.shortDate(it.date)}): ${Format.bytes(it.value)}"
        }
        chartCard.addView(chartView)
        body.addView(chartCard, Ui.lpMatchWrap(bottomDp = 14, ctx = this))

        // 5b. Custom Date Range Filter Card
        body.addView(buildDateFilterCard(d), Ui.lpMatchWrap(bottomDp = 14, ctx = this))

        // 6. Top 5 Apps Card
        val appsCard = card(16, 20f)
        val appsHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        appsHeader.addView(Ui.label(this, "أكثر التطبيقات استهلاكاً", 15.5f, p.textPrimary, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        appsHeader.addView(Ui.label(this, "عرض الكل ←", 13f, p.primary, bold = true).apply {
            setOnClickListener {
                currentTab = 1
                renderNavBar()
                renderCurrentTab()
            }
        })
        appsCard.addView(appsHeader)
        appsCard.addView(Ui.vSpace(this, 10))

        if (d.topApps.isEmpty()) {
            appsCard.addView(Ui.label(this, "لسه مفيش بيانات تطبيقات مسجلة في الدورة دي.", 13f, p.textSecondary).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(this@MainActivity, 14), 0, Ui.dp(this@MainActivity, 10))
            })
        } else {
            val totalForShare = d.topApps.sumOf { it.total }.coerceAtLeast(1L)
            val maxApp = d.topApps.maxOf { it.total }.coerceAtLeast(1L)
            d.topApps.forEachIndexed { idx, app ->
                appsCard.addView(appRowView(app, d.netKey, totalForShare, maxApp))
                if (idx < d.topApps.lastIndex) {
                    appsCard.addView(View(this).apply {
                        setBackgroundColor(p.border)
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 1)).apply {
                            topMargin = Ui.dp(this@MainActivity, 10)
                            bottomMargin = Ui.dp(this@MainActivity, 10)
                        }
                    })
                }
            }
        }
        body.addView(appsCard, Ui.lpMatchWrap(bottomDp = 12, ctx = this))

        // Subtle note when displaying system-wide stats vs per-SSID
        if (d.isSystem) {
            val note = card(12, 16f, p.accentSoft).apply {
                background = Ui.cardBg(this@MainActivity, p.accentSoft, 16f)
            }
            note.addView(Ui.label(
                this,
                "يتم عرض إجمالي استهلاك الواي فاي مباشرة من النظام لظهور البيانات التاريخية فوراً، ومن تبويب «الشبكات» يمكنك متابعة كل شبكة واي فاي لوحدها.",
                12f, p.textPrimary
            ))
            body.addView(note, Ui.lpMatchWrap(bottomDp = 8, ctx = this))
        }
    }

    private fun heroMiniMetric(label: String, value: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = Ui.cardBg(this@MainActivity, Color.parseColor("#24FFFFFF"), 14f)
            setPadding(Ui.dp(this@MainActivity, 6), Ui.dp(this@MainActivity, 9), Ui.dp(this@MainActivity, 6), Ui.dp(this@MainActivity, 9))
            addView(Ui.label(this@MainActivity, value, 13.5f, Color.WHITE, bold = true, maxLines = 1))
            addView(Ui.vSpace(this@MainActivity, 2))
            addView(Ui.label(this@MainActivity, label, 10.5f, Color.parseColor("#DCEEFF"), maxLines = 1))
        }
    }

    private fun liveMetricCol(title: String, initial: String, valColor: Int): Pair<LinearLayout, TextView> {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        col.addView(Ui.label(this, title, 11f, p.textSecondary, maxLines = 1))
        col.addView(Ui.vSpace(this, 2))
        val tv = Ui.label(this, initial, 12.5f, valColor, bold = true, maxLines = 1)
        col.addView(tv)
        return col to tv
    }

    private fun verticalDivider(): View = View(this).apply {
        setBackgroundColor(p.border)
        layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 1), Ui.dp(this@MainActivity, 28))
    }

    private fun statTile(title: String, value: String, subtitle: String, accent: Int): LinearLayout {
        return card(14, 18f).apply {
            val head = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            head.addView(View(this@MainActivity).apply {
                background = Ui.pillBg(this@MainActivity, accent)
                layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 8))
            })
            head.addView(Ui.hSpace(this@MainActivity, 6))
            head.addView(Ui.label(this@MainActivity, title, 12.5f, p.textSecondary, bold = true))
            addView(head)
            addView(Ui.vSpace(this@MainActivity, 8))
            addView(Ui.label(this@MainActivity, value, 19f, p.textPrimary, bold = true, maxLines = 1))
            addView(Ui.vSpace(this@MainActivity, 2))
            addView(Ui.label(this@MainActivity, subtitle, 11f, p.textMuted, maxLines = 1))
        }
    }

    private fun updateLiveStrip() {
        val dTv = liveDownTv ?: return
        val uTv = liveUpTv ?: return
        val sTv = liveSignalTv ?: return
        val sBars = liveSignalBars ?: return
        val lTv = liveLinkTv ?: return

        val now = System.currentTimeMillis()
        val rxAll = (TrafficStats.getTotalRxBytes() - TrafficStats.getMobileRxBytes().coerceAtLeast(0L)).coerceAtLeast(0L)
        val txAll = (TrafficStats.getTotalTxBytes() - TrafficStats.getMobileTxBytes().coerceAtLeast(0L)).coerceAtLeast(0L)
        if (lastRxTotal >= 0L && now > lastSpeedTime && isWifiActive()) {
            val dt = (now - lastSpeedTime) / 1000.0
            val downSpd = ((rxAll - lastRxTotal).coerceAtLeast(0L) / dt).toLong()
            val upSpd = ((txAll - lastTxTotal).coerceAtLeast(0L) / dt).toLong()
            dTv.text = Format.speed(downSpd)
            uTv.text = Format.speed(upSpd)
        } else if (!isWifiActive()) {
            dTv.text = Format.ltr("0 B/s")
            uTv.text = Format.ltr("0 B/s")
        }
        lastRxTotal = rxAll
        lastTxTotal = txAll
        lastSpeedTime = now

        try {
            @Suppress("DEPRECATION")
            val info = applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
            if (info != null && isWifiActive()) {
                val (sigTxt, lvl) = Format.signalLabel(info.rssi)
                sTv.text = sigTxt
                sBars.setLevel(lvl)
                val spd = info.linkSpeed
                lTv.text = if (spd > 0) Format.ltr("$spd Mbps") else "—"
            } else {
                sTv.text = "غير متصل"
                sBars.setLevel(0)
                lTv.text = "—"
            }
        } catch (_: Exception) {
        }
    }

    private fun appRowView(entry: AppUsageEntry, netKey: String, totalShareBase: Long, maxBarBase: Long): LinearLayout {
        val meta = getAppMeta(entry.uid)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener { showAppDetailDialog(entry, meta, netKey) }
        }

        // Real app icon (or clean monogram circle)
        if (meta.icon != null) {
            row.addView(ImageView(this).apply {
                setImageDrawable(meta.icon)
                layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 42), Ui.dp(this@MainActivity, 42))
            })
        } else {
            val badge = FrameLayout(this).apply {
                background = Ui.pillBg(this@MainActivity, p.accentSoft)
                layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 42), Ui.dp(this@MainActivity, 42))
            }
            val ch = meta.label.firstOrNull()?.toString() ?: "?"
            badge.addView(Ui.label(this, ch, 17f, p.primary, bold = true).apply {
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            })
            row.addView(badge)
        }
        row.addView(Ui.hSpace(this, 12))

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val topLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topLine.addView(Ui.label(this, meta.label, 14f, p.textPrimary, bold = true, maxLines = 1).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topLine.addView(Ui.hSpace(this, 8))
        topLine.addView(Ui.label(this, Format.bytes(entry.total), 13.5f, p.primary, bold = true))
        col.addView(topLine)

        col.addView(Ui.vSpace(this, 5))
        col.addView(GradientBarView(this, p.track, p.primaryDeep, p.cyan).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 6))
            setProgress(entry.total.toFloat() / maxBarBase.coerceAtLeast(1L).toFloat())
        })
        col.addView(Ui.vSpace(this, 4))

        val sharePct = entry.total * 100.0 / totalShareBase.coerceAtLeast(1L)
        val metaLine = "↓ ${Format.bytes(entry.rx)}   ↑ ${Format.bytes(entry.tx)}   •   ${Format.percent(sharePct)}"
        col.addView(Ui.label(this, metaLine, 11f, p.textSecondary, maxLines = 1))
        row.addView(col)
        return row
    }

    // =========================================================================
    // TAB 1: APPS BREAKDOWN
    // =========================================================================
    private fun renderAppsTab() {
        val (scroll, body) = makeScrollPage(20)
        val netKey = Store.activeNet(this).let {
            if (it == Store.SYSTEM_KEY || Store.networks(this).contains(it)) it else Store.SYSTEM_KEY
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(Ui.label(this, "استهلاك التطبيقات", 22f, p.textPrimary, bold = true))
        titleCol.addView(Ui.label(this, Format.ltr(Store.alias(this, netKey)), 12.5f, p.textSecondary))
        header.addView(titleCol)
        header.addView(Ui.button(this, if (appsSortByName) "الاسم" else "الأعلى", p.card, p.primary, p, 999f, p.border, 7, 14, 12.5f) {
            appsSortByName = !appsSortByName
            renderAppsTab()
        })
        body.addView(header, Ui.lpMatchWrap(bottomDp = 12, ctx = this))

        // Period chips
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val periods = listOf(
            "today" to "النهارده",
            "week" to "7 أيام",
            "cycle" to "الدورة",
            "prev" to "السابقة",
            "custom" to "مخصص"
        )
        periods.forEachIndexed { idx, (key, title) ->
            val active = appsPeriod == key
            chipRow.addView(Ui.label(this, title, 11.5f, if (active) Color.WHITE else p.textSecondary, bold = active).apply {
                gravity = Gravity.CENTER
                background = if (active) Ui.pillBg(this@MainActivity, p.primary) else Ui.pillBg(this@MainActivity, p.card, p.border)
                setPadding(Ui.dp(this@MainActivity, 6), Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 6), Ui.dp(this@MainActivity, 8))
                setOnClickListener {
                    appsPeriod = key
                    renderAppsTab()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (idx < periods.lastIndex) chipRow.addView(Ui.hSpace(this, 5))
        }
        body.addView(chipRow, Ui.lpMatchWrap(bottomDp = 10, ctx = this))

        val curFrom = Store.filterFrom(this)
        val curTo = Store.filterTo(this)
        if (appsPeriod == "custom") {
            val rangeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rangeRow.addView(datePill("من:", curFrom) { picked ->
                Store.setFilterRange(this, picked, curTo)
                renderAppsTab()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            rangeRow.addView(Ui.hSpace(this, 8))
            rangeRow.addView(datePill("إلى:", curTo) { picked ->
                Store.setFilterRange(this, curFrom, picked)
                renderAppsTab()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            body.addView(rangeRow, Ui.lpMatchWrap(bottomDp = 10, ctx = this))
        }

        // Search input
        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.cardBg(this@MainActivity, p.card, 16f, p.border, 1f)
            setPadding(Ui.dp(this@MainActivity, 14), Ui.dp(this@MainActivity, 4), Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 4))
        }
        val et = EditText(this).apply {
            hint = "ابحث عن تطبيق…"
            setText(appsSearch)
            setSelection(text.length)
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = null
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val listHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val summaryTv = Ui.label(this, "جاري تحميل القائمة…", 12.5f, p.textSecondary)
        searchBox.addView(et)
        val clearBtn = Ui.label(this, "✕", 14f, p.textMuted).apply {
            visibility = if (appsSearch.isEmpty()) View.GONE else View.VISIBLE
            setPadding(Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 6), Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 6))
            setOnClickListener { et.setText("") }
        }
        searchBox.addView(clearBtn)
        body.addView(searchBox, Ui.lpMatchWrap(bottomDp = 10, ctx = this))
        body.addView(summaryTv, Ui.lpMatchWrap(bottomDp = 10, ctx = this))
        body.addView(listHolder)
        setContent(scroll)

        io.execute {
            val today = LocalDate.now()
            val cycle = Format.cycleInfo(Store.renewalDay(this, netKey), today)
            val rawMap = when (appsPeriod) {
                "today" -> Store.getAppsForPeriod(this, netKey, today, today)
                "week" -> Store.getAppsForPeriod(this, netKey, today.minusDays(6), today)
                "prev" -> Store.getAppsForPeriod(this, netKey, cycle.prevStart, cycle.prevEnd)
                "custom" -> Store.getAppsForPeriod(this, netKey, curFrom, curTo)
                else -> Store.getEffectiveCycleApps(this, netKey, cycle, today)
            }
            val entries = rawMap
                .entries
                .map { AppUsageEntry(it.key, it.value.rx, it.value.tx) }
                .filter { it.total > 0L }
            entries.forEach { getAppMeta(it.uid) }

            uiHandler.post {
                if (isFinishing || isDestroyed || currentTab != 1) return@post
                fun drawFiltered() {
                    listHolder.removeAllViews()
                    val q = appsSearch.trim().lowercase()
                    var filtered = entries.filter {
                        q.isEmpty() || getAppMeta(it.uid).label.lowercase().contains(q)
                    }
                    filtered = if (appsSortByName) filtered.sortedBy { getAppMeta(it.uid).label.lowercase() }
                    else filtered.sortedByDescending { it.total }

                    val sumBytes = filtered.sumOf { it.total }
                    summaryTv.text = "عدد التطبيقات: ${filtered.size}   •   الإجمالي: ${Format.bytes(sumBytes)}"
                    if (filtered.isEmpty()) {
                        val empty = card(24, 18f)
                        empty.addView(Ui.label(this, "مفيش تطبيقات مطابقة للفترة دي.", 14f, p.textSecondary).apply {
                            gravity = Gravity.CENTER
                        })
                        listHolder.addView(empty)
                        return
                    }
                    val totalBase = sumBytes.coerceAtLeast(1L)
                    val maxBase = filtered.maxOf { it.total }.coerceAtLeast(1L)
                    val container = card(14, 20f)
                    filtered.forEachIndexed { idx, app ->
                        container.addView(appRowView(app, netKey, totalBase, maxBase))
                        if (idx < filtered.lastIndex) {
                            container.addView(View(this).apply {
                                setBackgroundColor(p.border)
                                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 1)).apply {
                                    topMargin = Ui.dp(this@MainActivity, 10)
                                    bottomMargin = Ui.dp(this@MainActivity, 10)
                                }
                            })
                        }
                    }
                    listHolder.addView(container)
                }

                drawFiltered()
                et.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        appsSearch = s?.toString() ?: ""
                        clearBtn.visibility = if (appsSearch.isEmpty()) View.GONE else View.VISIBLE
                        drawFiltered()
                    }
                    override fun afterTextChanged(s: Editable?) {}
                })
            }
        }
    }

    // =========================================================================
    // TAB 2: NETWORKS
    // =========================================================================
    private fun renderNetworksTab() {
        val (scroll, body) = makeScrollPage(20)
        body.addView(Ui.label(this, "الشبكات والباقات", 22f, p.textPrimary, bold = true))
        body.addView(Ui.label(this, "اختر الشبكة المعروضة أو عدّل حد الباقة ويوم التجديد", 12.5f, p.textSecondary))
        body.addView(Ui.vSpace(this, 14))

        val listHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(listHolder)
        setContent(scroll)

        io.execute {
            val today = LocalDate.now()
            val connected = getConnectedWifiSsid()
            val keys = listOf(Store.SYSTEM_KEY) + Store.networks(this)
            val summaries = keys.map { k ->
                val rDay = Store.renewalDay(this, k)
                val cycle = Format.cycleInfo(rDay, today)
                NetworkSummary(
                    key = k,
                    displayName = Store.alias(this, k),
                    todayBytes = Store.getEffectiveTodayTotal(this, k, cycle, today),
                    cycleBytes = Store.getEffectiveCycleTotal(this, k, cycle, today),
                    quotaGb = Store.quotaGb(this, k),
                    renewalDay = rDay,
                    isSystem = k == Store.SYSTEM_KEY
                )
            }
            uiHandler.post {
                if (isFinishing || isDestroyed || currentTab != 2) return@post
                val activeKey = Store.activeNet(this)
                summaries.forEach { ns ->
                    val isActive = activeKey == ns.key
                    val isConnectedNow = !ns.isSystem && ns.key == connected
                    val c = card(16, 20f).apply {
                        if (isActive) {
                            background = Ui.cardBg(this@MainActivity, p.card, 20f, p.primary, 2f)
                        }
                    }

                    val top = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    top.addView(LiveDotView(this, if (isConnectedNow || ns.isSystem && connected != null) p.success else p.textMuted).apply {
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 12))
                    })
                    top.addView(Ui.hSpace(this, 8))
                    val nameCol = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    nameCol.addView(Ui.label(this, Format.ltr(ns.displayName), 16f, p.textPrimary, bold = true, maxLines = 1))
                    val tagText = when {
                        ns.isSystem -> "بيانات كاملة مباشرة من نظام أندرويد"
                        isConnectedNow -> "متصل حالياً • تتبع خاص بالشبكة"
                        else -> "شبكة واي فاي محفوظة (${Format.ltr(ns.key)})"
                    }
                    nameCol.addView(Ui.label(this, tagText, 11.5f, if (isConnectedNow) p.success else p.textSecondary, maxLines = 1))
                    top.addView(nameCol)

                    if (isActive) {
                        top.addView(Ui.label(this, "نشطة", 11.5f, p.primary, bold = true).apply {
                            background = Ui.pillBg(this@MainActivity, p.accentSoft)
                            setPadding(Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 4), Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 4))
                        })
                    }
                    c.addView(top)
                    c.addView(Ui.vSpace(this, 12))

                    val quotaBytes = (ns.quotaGb * 1024.0 * 1024.0 * 1024.0).toLong()
                    val ratio = if (quotaBytes > 0L) (ns.cycleBytes.toFloat() / quotaBytes).coerceIn(0f, 1f) else 0f
                    c.addView(GradientBarView(this, p.track, p.primaryDeep, if (ratio >= 0.85f) p.danger else p.cyan).apply {
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 8))
                        setProgress(ratio)
                    })
                    c.addView(Ui.vSpace(this, 8))

                    val infoRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    infoRow.addView(Ui.label(this, "اليوم: ${Format.bytes(ns.todayBytes)}", 12.5f, p.textSecondary).apply {
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    val cycleStr = if (quotaBytes > 0L) "${Format.bytes(ns.cycleBytes)} / ${Format.gbValue(ns.quotaGb)}" else Format.bytes(ns.cycleBytes)
                    infoRow.addView(Ui.label(this, cycleStr, 12.5f, p.textPrimary, bold = true))
                    c.addView(infoRow)
                    val nsCycle = Format.cycleInfo(ns.renewalDay, today)
                    val resetTs = Store.resetTimestampMs(this, ns.key, nsCycle)
                    val renewLine = if (resetTs > 0L) {
                        "يوم التجديد: ${ns.renewalDay} • مُصفّر منذ ${Format.ltr(formatTimestampShort(resetTs))}"
                    } else {
                        "يوم تجديد الباقة: ${ns.renewalDay} من كل شهر"
                    }
                    c.addView(Ui.label(this, renewLine, 11.5f, if (resetTs > 0L) p.primary else p.textMuted))

                    c.addView(Ui.vSpace(this, 12))
                    val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    if (!isActive) {
                        actions.addView(Ui.button(this, "عرض", p.primary, Color.WHITE, p, 12f, 0, 9, 12, 12.5f) {
                            Store.setActiveNet(this, ns.key)
                            currentTab = 0
                            renderNavBar()
                            renderCurrentTab()
                        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        actions.addView(Ui.hSpace(this, 6))
                    }
                    actions.addView(Ui.button(this, "تصفير", p.warningSoft, p.warning, p, 12f, 0, 9, 10, 12.5f) {
                        showResetCycleDialog(ns.key)
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    actions.addView(Ui.hSpace(this, 6))
                    actions.addView(Ui.button(this, "الباقة", p.cardAlt, p.textPrimary, p, 12f, 0, 9, 10, 12.5f) {
                        showNetworkConfigDialog(ns.key)
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    if (!ns.isSystem) {
                        actions.addView(Ui.hSpace(this, 6))
                        actions.addView(Ui.button(this, "حذف", p.dangerSoft, p.danger, p, 12f, 0, 9, 12, 12.5f) {
                            confirmDialog("حذف سجل الشبكة؟", "هيتم حذف بيانات استهلاك ${Format.ltr(ns.displayName)} فقط.") {
                                Store.clearNetwork(this, ns.key)
                                renderNetworksTab()
                            }
                        })
                    }
                    c.addView(actions)
                    listHolder.addView(c, Ui.lpMatchWrap(bottomDp = 12, ctx = this))
                }

                val tip = card(14, 16f, p.accentSoft).apply {
                    background = Ui.cardBg(this@MainActivity, p.accentSoft, 16f)
                }
                tip.addView(Ui.label(
                    this,
                    "معلومة: خدمة الخلفية بتسجل تلقائياً استهلاك كل شبكة واي فاي تتصل بيها لوحدها. لو غيرت الشبكة لراوتر تاني هيظهر كبطاقة مستقلة هنا بعد أول تحديث.",
                    12f, p.textPrimary
                ))
                listHolder.addView(tip)
            }
        }
    }

    // =========================================================================
    // TAB 3: SETTINGS
    // =========================================================================
    private fun renderSettingsTab() {
        val (scroll, body) = makeScrollPage(24)
        val activeKey = Store.activeNet(this).let {
            if (it == Store.SYSTEM_KEY || Store.networks(this).contains(it)) it else Store.SYSTEM_KEY
        }

        body.addView(Ui.label(this, "الإعدادات", 22f, p.textPrimary, bold = true))
        body.addView(Ui.label(this, "تخصيص الباقة، التنبيهات، والمظهر", 12.5f, p.textSecondary))
        body.addView(Ui.vSpace(this, 14))

        // 1. Quota & Cycle Settings Card
        val quotaCard = card(16, 20f)
        quotaCard.addView(Ui.label(this, "باقة الشبكة النشطة (${Format.ltr(Store.alias(this, activeKey))})", 15f, p.textPrimary, bold = true))
        quotaCard.addView(Ui.vSpace(this, 6))
        val curQuota = Store.quotaGb(this, activeKey)
        val curDay = Store.renewalDay(this, activeKey)
        quotaCard.addView(Ui.label(
            this,
            "الحد الحالي: ${if (curQuota > 0) Format.gbValue(curQuota) else "غير محدد"}   •   يوم التجديد: $curDay",
            13f, p.textSecondary
        ))
        quotaCard.addView(Ui.vSpace(this, 10))

        // Popular Egyptian & global home Wi-Fi quota presets
        val presets = listOf(140.0, 200.0, 250.0, 300.0, 500.0, 1000.0)
        val prRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val prRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        presets.forEachIndexed { idx, gb ->
            val selected = curQuota == gb
            val chip = Ui.button(
                this,
                if (gb >= 1000.0) Format.ltr("1 TB") else Format.gbValue(gb),
                if (selected) p.primary else p.cardAlt,
                if (selected) Color.WHITE else p.textPrimary,
                p, 12f, 0, 9, 8, 12.5f
            ) {
                Store.setQuotaGb(this, activeKey, gb)
                renderSettingsTab()
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            if (idx < 3) {
                prRow1.addView(chip, lp)
                if (idx < 2) prRow1.addView(Ui.hSpace(this, 8))
            } else {
                prRow2.addView(chip, lp)
                if (idx < 5) prRow2.addView(Ui.hSpace(this, 8))
            }
        }
        quotaCard.addView(prRow1, Ui.lpMatchWrap(bottomDp = 8, ctx = this))
        quotaCard.addView(prRow2, Ui.lpMatchWrap(bottomDp = 10, ctx = this))
        quotaCard.addView(Ui.button(this, "تخصيص الباقة ويوم التجديد", p.accentSoft, p.primary, p, 12f, 0, 10, 14, 13.5f) {
            showNetworkConfigDialog(activeKey)
        }, Ui.lpMatchWrap(bottomDp = 8, ctx = this))
        quotaCard.addView(Ui.button(this, "إعادة الاستهلاك للصفر (الدورة الحالية)", p.warningSoft, p.warning, p, 12f, 0, 10, 14, 13.5f) {
            showResetCycleDialog(activeKey)
        })
        val activeCycle = Format.cycleInfo(curDay)
        val activeResetTs = Store.resetTimestampMs(this, activeKey, activeCycle)
        if (activeResetTs > 0L) {
            quotaCard.addView(Ui.vSpace(this, 8))
            quotaCard.addView(Ui.button(
                this,
                "إلغاء التصفير (مُصفّر منذ ${Format.ltr(formatTimestampShort(activeResetTs))})",
                p.cardAlt, p.textSecondary, p, 12f, 0, 9, 12, 12.5f
            ) {
                confirmDialog("إلغاء التصفير؟", "العدّاد هيرجع يعرض استهلاك الدورة الكامل بدون حذف أي بيانات.") {
                    Store.clearCycleReset(this, activeKey)
                    renderSettingsTab()
                }
            })
        }
        body.addView(quotaCard, Ui.lpMatchWrap(bottomDp = 12, ctx = this))

        // 2. Theme Selector Card
        val themeCard = card(16, 20f)
        themeCard.addView(Ui.label(this, "مظهر التطبيق", 15f, p.textPrimary, bold = true))
        themeCard.addView(Ui.vSpace(this, 10))
        val curTheme = Store.themeMode(this)
        val tRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("system" to "تلقائي", "dark" to "داكن", "light" to "فاتح").forEachIndexed { idx, (mode, label) ->
            val active = curTheme == mode
            tRow.addView(Ui.button(
                this, label,
                if (active) p.primary else p.cardAlt,
                if (active) Color.WHITE else p.textPrimary,
                p, 12f, 0, 10, 10, 13.5f
            ) {
                Store.setThemeMode(this, mode)
                recreate()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (idx < 2) tRow.addView(Ui.hSpace(this, 8))
        }
        themeCard.addView(tRow)
        body.addView(themeCard, Ui.lpMatchWrap(bottomDp = 12, ctx = this))

        // 3. Alerts & Background Card
        val bgCard = card(16, 20f)
        bgCard.addView(Ui.label(this, "التنبيهات والعمل في الخلفية", 15f, p.textPrimary, bold = true))
        bgCard.addView(Ui.vSpace(this, 10))

        val alertRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val alertTxt = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        alertTxt.addView(Ui.label(this, "تنبيهات استهلاك الباقة", 14f, p.textPrimary, bold = true))
        alertTxt.addView(Ui.label(this, "إشعار تلقائي عند 80% و 95% من الباقة", 11.5f, p.textSecondary))
        alertRow.addView(alertTxt)
        val alertSwitch = Switch(this).apply {
            isChecked = Store.alertsEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Store.setAlertsEnabled(this@MainActivity, checked)
            }
        }
        alertRow.addView(alertSwitch)
        bgCard.addView(alertRow)
        bgCard.addView(View(this).apply {
            setBackgroundColor(p.border)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 1)).apply {
                topMargin = Ui.dp(this@MainActivity, 12); bottomMargin = Ui.dp(this@MainActivity, 12)
            }
        })

        val batOk = isIgnoringBatteryOptimizations()
        bgCard.addView(settingsActionRow(
            title = "تشغيل مستمر بدون إيقاف البطارية",
            subtitle = if (batOk) "مستثنى من توفير البطارية ✓" else "اضغط لمنع النظام من إيقاف التتبع في الخلفية",
            badge = if (batOk) "مفعّل" else "مقترح",
            badgeOk = batOk
        ) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        })

        bgCard.addView(View(this).apply {
            setBackgroundColor(p.border)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 1)).apply {
                topMargin = Ui.dp(this@MainActivity, 12); bottomMargin = Ui.dp(this@MainActivity, 12)
            }
        })
        bgCard.addView(settingsActionRow(
            title = "صلاحيات التطبيق والموقع",
            subtitle = if (isGpsEnabled()) "الـ GPS شغال ✓ • فتح معلومات التطبيق" else "تأكد من تشغيل GPS لضمان قراءة اسم الشبكة",
            badge = "فتح",
            badgeOk = isGpsEnabled()
        ) { openAppInfo() })
        body.addView(bgCard, Ui.lpMatchWrap(bottomDp = 12, ctx = this))

        // 4. Data Export & Reset Card
        val dataCard = card(16, 20f)
        dataCard.addView(Ui.label(this, "البيانات والتقارير", 15f, p.textPrimary, bold = true))
        dataCard.addView(Ui.vSpace(this, 10))
        dataCard.addView(Ui.button(this, "مشاركة تقرير الاستهلاك (CSV)", p.accentSoft, p.primary, p, 12f, 0, 11, 14, 13.5f) {
            exportReport(activeKey)
        }, Ui.lpMatchWrap(bottomDp = 8, ctx = this))
        dataCard.addView(Ui.button(this, "مسح بيانات التتبع المحلية", p.dangerSoft, p.danger, p, 12f, 0, 11, 14, 13.5f) {
            confirmDialog("مسح كل بيانات التتبع؟", "سيتم مسح السجل المحلي للشبكات فقط (بيانات النظام نفسها لا تتأثر).") {
                Store.clearAllData(this)
                Toast.makeText(this, "تم المسح", Toast.LENGTH_SHORT).show()
                renderSettingsTab()
            }
        })
        body.addView(dataCard, Ui.lpMatchWrap(bottomDp = 12, ctx = this))

        // 5. About Card
        val about = card(16, 20f).apply { gravity = Gravity.CENTER }
        about.addView(FrameLayout(this).apply {
            background = Ui.heroGradient(this@MainActivity, 999f)
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 52), Ui.dp(this@MainActivity, 52))
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_launcher_foreground)
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            })
        })
        about.addView(Ui.vSpace(this, 8))
        about.addView(Ui.label(this, "استهلاك الواي فاي", 15f, p.textPrimary, bold = true))
        about.addView(Ui.label(this, Format.ltr("Version 2.2 (Build 5)"), 12f, p.textSecondary))
        body.addView(about)

        setContent(scroll)
    }

    private fun settingsActionRow(title: String, subtitle: String, badge: String, badgeOk: Boolean, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            val txt = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            txt.addView(Ui.label(this@MainActivity, title, 13.5f, p.textPrimary, bold = true))
            txt.addView(Ui.label(this@MainActivity, subtitle, 11.5f, p.textSecondary))
            addView(txt)
            addView(Ui.hSpace(this@MainActivity, 8))
            addView(Ui.label(this@MainActivity, badge, 11.5f, if (badgeOk) p.success else p.warning, bold = true).apply {
                background = Ui.pillBg(this@MainActivity, if (badgeOk) p.successSoft else p.warningSoft)
                setPadding(Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 5), Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 5))
            })
        }
    }

    // =========================================================================
    // DIALOGS & HELPERS
    // =========================================================================
    private fun showNetworkConfigDialog(netKey: String) {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 16), Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 8))
        }

        val nameInput = EditText(this).apply {
            hint = "اسم الشبكة المعروض"
            setText(Store.alias(this@MainActivity, netKey))
            isSingleLine = true
        }
        if (netKey != Store.SYSTEM_KEY) {
            wrap.addView(Ui.label(this, "اسم مختصر للشبكة", 12.5f, p.textSecondary))
            wrap.addView(nameInput)
            wrap.addView(Ui.vSpace(this, 10))
        }

        wrap.addView(Ui.label(this, "حد الباقة الشهري (GB) — ضع 0 لإلغاء الحد", 12.5f, p.textSecondary))
        val curQ = Store.quotaGb(this, netKey)
        val quotaInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(if (curQ % 1.0 == 0.0) curQ.toInt().toString() else curQ.toString())
            isSingleLine = true
        }
        wrap.addView(quotaInput)
        wrap.addView(Ui.vSpace(this, 10))

        wrap.addView(Ui.label(this, "يوم تجديد الباقة (1 إلى 31)", 12.5f, p.textSecondary))
        val dayPicker = NumberPicker(this).apply {
            minValue = 1
            maxValue = 31
            value = Store.renewalDay(this@MainActivity, netKey)
        }
        wrap.addView(dayPicker)

        AlertDialog.Builder(this)
            .setTitle("إعدادات باقة ${Format.ltr(Store.alias(this, netKey))}")
            .setView(wrap)
            .setPositiveButton("حفظ") { _, _ ->
                if (netKey != Store.SYSTEM_KEY) {
                    Store.setAlias(this, netKey, nameInput.text.toString())
                }
                val parsed = quotaInput.text.toString().toDoubleOrNull() ?: curQ
                Store.setQuotaGb(this, netKey, parsed.coerceAtLeast(0.0))
                Store.setRenewalDay(this, netKey, dayPicker.value)
                ensureServiceRunning()
                renderCurrentTab()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showAppDetailDialog(entry: AppUsageEntry, meta: AppMeta, netKey: String) {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 16), Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 8))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (meta.icon != null) {
            head.addView(ImageView(this).apply {
                setImageDrawable(meta.icon)
                layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 48), Ui.dp(this@MainActivity, 48))
            })
            head.addView(Ui.hSpace(this, 12))
        }
        val ht = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ht.addView(Ui.label(this, meta.label, 17f, p.textPrimary, bold = true))
        meta.pkg?.let { ht.addView(Ui.label(this, Format.ltr(it), 11.5f, p.textSecondary)) }
        head.addView(ht)
        wrap.addView(head)
        wrap.addView(Ui.vSpace(this, 14))

        wrap.addView(detailRow("إجمالي الفترة:", Format.bytes(entry.total), p.primary))
        wrap.addView(detailRow("التحميل (Download):", Format.bytes(entry.rx), p.cyan))
        wrap.addView(detailRow("الرفع (Upload):", Format.bytes(entry.tx), p.textPrimary))

        val rxRatio = if (entry.total > 0) entry.rx.toFloat() / entry.total else 0f
        wrap.addView(Ui.vSpace(this, 8))
        wrap.addView(GradientBarView(this, p.track, p.cyan, p.primaryDeep).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 8))
            setProgress(rxRatio)
        })
        wrap.addView(Ui.vSpace(this, 4))
        wrap.addView(Ui.label(
            this,
            "نسبة التحميل ${Format.percent(rxRatio * 100.0)}  •  الرفع ${Format.percent((1f - rxRatio) * 100.0)}",
            11.5f, p.textSecondary
        ))

        val builder = AlertDialog.Builder(this).setView(wrap).setNegativeButton("إغلاق", null)
        if (meta.pkg != null) {
            builder.setPositiveButton("معلومات التطبيق") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${meta.pkg}")))
                } catch (_: Exception) {
                }
            }
        }
        builder.show()
    }

    private fun detailRow(label: String, value: String, color: Int): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@MainActivity, 5), 0, Ui.dp(this@MainActivity, 5))
            addView(Ui.label(this@MainActivity, label, 13.5f, p.textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Ui.label(this@MainActivity, value, 14f, color, bold = true))
        }
    }

    private fun buildDateFilterCard(d: DashboardData): LinearLayout {
        val c = card(16, 20f)
        val spanDays = (java.time.temporal.ChronoUnit.DAYS.between(d.filterFrom, d.filterTo) + 1L).coerceAtLeast(1L)

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(Ui.label(this, "فلتر الأيام (من - إلى)", 15.5f, p.textPrimary, bold = true))
        titleCol.addView(Ui.label(this, "احسب الاستهلاك لأي فترة تاريخية محددة", 11.5f, p.textSecondary))
        head.addView(titleCol)
        head.addView(Ui.label(this, "$spanDays يوم", 11.5f, p.primary, bold = true).apply {
            background = Ui.pillBg(this@MainActivity, p.accentSoft)
            setPadding(Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 4), Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 4))
        })
        c.addView(head)
        c.addView(Ui.vSpace(this, 10))

        // From / To Date Pickers
        val pickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pickRow.addView(datePill("من:", d.filterFrom) { picked ->
            Store.setFilterRange(this, picked, d.filterTo)
            renderDashboard()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        pickRow.addView(Ui.hSpace(this, 8))
        pickRow.addView(datePill("إلى:", d.filterTo) { picked ->
            Store.setFilterRange(this, d.filterFrom, picked)
            renderDashboard()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        c.addView(pickRow)
        c.addView(Ui.vSpace(this, 8))

        // Quick preset chips
        val today = LocalDate.now()
        val prevMonth = java.time.YearMonth.from(today).minusMonths(1)
        val presets = listOf(
            Triple("هذا الشهر", today.withDayOfMonth(1), today),
            Triple("7 أيام", today.minusDays(6), today),
            Triple("30 يوم", today.minusDays(29), today),
            Triple("الشهر الماضي", prevMonth.atDay(1), prevMonth.atEndOfMonth())
        )
        val prRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        presets.forEachIndexed { idx, (lbl, pf, pt) ->
            val active = d.filterFrom == pf && d.filterTo == pt
            prRow.addView(Ui.label(this, lbl, 11f, if (active) Color.WHITE else p.textSecondary, bold = active).apply {
                gravity = Gravity.CENTER
                background = if (active) Ui.pillBg(this@MainActivity, p.primary) else Ui.pillBg(this@MainActivity, p.cardAlt)
                setPadding(Ui.dp(this@MainActivity, 6), Ui.dp(this@MainActivity, 6), Ui.dp(this@MainActivity, 6), Ui.dp(this@MainActivity, 6))
                setOnClickListener {
                    Store.setFilterRange(this@MainActivity, pf, pt)
                    renderDashboard()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (idx < presets.lastIndex) prRow.addView(Ui.hSpace(this, 5))
        }
        c.addView(prRow)
        c.addView(Ui.vSpace(this, 10))

        // Result summary box
        val avgBytes = d.filterTotalBytes / spanDays
        val peak = d.filterBars.maxByOrNull { it.value }
        val resultBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.cardBg(this@MainActivity, p.accentSoft, 16f)
            setPadding(Ui.dp(this@MainActivity, 14), Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 14), Ui.dp(this@MainActivity, 12))
        }
        val totalCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f)
        }
        totalCol.addView(Ui.label(this, "إجمالي الفترة", 11.5f, p.textSecondary))
        totalCol.addView(Ui.label(this, Format.bytes(d.filterTotalBytes), 22f, p.primary, bold = true, maxLines = 1))
        resultBox.addView(totalCol)

        val metaCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        metaCol.addView(Ui.label(this, "المتوسط: ${Format.bytes(avgBytes)} / يوم", 11.5f, p.textPrimary, bold = true, maxLines = 1))
        if (peak != null && peak.value > 0L) {
            metaCol.addView(Ui.label(this, "أعلى يوم: ${Format.shortDate(peak.date)} (${Format.bytes(peak.value)})", 11f, p.textSecondary, maxLines = 1))
        }
        resultBox.addView(metaCol)
        c.addView(resultBox)

        // Interactive bar chart for custom range
        if (d.filterBars.size >= 2) {
            c.addView(Ui.vSpace(this, 8))
            val barInfoTv = Ui.label(this, "اضغط على أي عمود لمعرفة استهلاك اليوم", 11.5f, p.textSecondary)
            c.addView(barInfoTv)
            val rangeChart = BarChartView(this, p).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 165))
                onBarSelected = { pt ->
                    barInfoTv.text = "${Format.dayShortAr(pt.date)} (${formatDateDisplay(pt.date)}): ${Format.bytes(pt.value)}"
                }
            }
            val peakIdx = d.filterBars.indices.maxByOrNull { d.filterBars[it].value } ?: d.filterBars.lastIndex
            rangeChart.setData(d.filterBars, selectIdx = peakIdx, animate = false)
            d.filterBars.getOrNull(peakIdx)?.let {
                barInfoTv.text = "${Format.dayShortAr(it.date)} (${formatDateDisplay(it.date)}): ${Format.bytes(it.value)}"
            }
            c.addView(rangeChart)
        }

        c.addView(Ui.vSpace(this, 10))
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(Ui.button(this, "تطبيقات الفترة ←", p.primary, Color.WHITE, p, 12f, 0, 9, 12, 12.5f) {
            appsPeriod = "custom"
            currentTab = 1
            renderNavBar()
            renderCurrentTab()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f))
        btnRow.addView(Ui.hSpace(this, 8))
        btnRow.addView(Ui.button(this, "مشاركة CSV", p.cardAlt, p.textPrimary, p, 12f, 0, 9, 12, 12.5f) {
            exportReport(d.netKey, d.filterFrom, d.filterTo)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        c.addView(btnRow)
        return c
    }

    private fun datePill(prefix: String, date: LocalDate, onPicked: (LocalDate) -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = Ui.ripple(this@MainActivity, Ui.cardBg(this@MainActivity, p.cardAlt, 12f, p.border, 1f), p.ripple)
            setPadding(Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 10))
            isClickable = true
            isFocusable = true
            setOnClickListener { pickDate(date, onPicked) }
            addView(Ui.label(this@MainActivity, "$prefix ", 12f, p.textSecondary))
            addView(Ui.label(this@MainActivity, formatDateDisplay(date), 12.5f, p.primary, bold = true))
        }
    }

    private fun formatDateDisplay(d: LocalDate): String =
        Format.ltr(String.format(java.util.Locale.US, "%d-%d-%d", d.dayOfMonth, d.monthValue, d.year))

    private fun formatTimestampShort(ms: Long): String {
        val dt = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
        return String.format(java.util.Locale.US, "%d/%d %02d:%02d", dt.dayOfMonth, dt.monthValue, dt.hour, dt.minute)
    }

    private fun pickDate(initial: LocalDate, onPicked: (LocalDate) -> Unit) {
        val dlg = DatePickerDialog(
            this,
            { _, y, m, d ->
                val chosen = LocalDate.of(y, m + 1, d)
                onPicked(chosen)
            },
            initial.year,
            initial.monthValue - 1,
            initial.dayOfMonth
        )
        dlg.datePicker.maxDate = System.currentTimeMillis()
        dlg.show()
    }

    private fun showResetCycleDialog(netKey: String) {
        val today = LocalDate.now()
        val rDay = Store.renewalDay(this, netKey)
        val cycle = Format.cycleInfo(rDay, today)
        val isAlreadyReset = Store.isResetActiveForCycle(this, netKey, cycle)

        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 14), Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 6))
        }
        wrap.addView(Ui.label(
            this,
            "هيتم تصفير عدّاد الدورة الحالية فقط لشبكة ${Format.ltr(Store.alias(this, netKey))} ليبدأ الحساب من 0.0 MB من اللحظة دي.\n\nكل السجل التاريخي القديم هيفضل محفوظ بالكامل عشان فلتر الأيام يفضل شغال بدقة.",
            13.5f, p.textPrimary
        ))
        wrap.addView(Ui.vSpace(this, 10))
        val updateRenewCb = CheckBox(this).apply {
            text = "تغيير يوم تجديد الباقة ليوم النهارده (${today.dayOfMonth})"
            setTextColor(p.textPrimary)
            isChecked = false
        }
        wrap.addView(updateRenewCb)

        val builder = AlertDialog.Builder(this)
            .setTitle("إعادة الاستهلاك للصفر")
            .setView(wrap)
            .setPositiveButton("تصفير الآن") { _, _ ->
                if (io.isShutdown) return@setPositiveButton
                io.execute {
                    if (updateRenewCb.isChecked) {
                        Store.setRenewalDay(this, netKey, today.dayOfMonth)
                    }
                    val targetCycle = Format.cycleInfo(Store.renewalDay(this, netKey), today)
                    Store.resetCycleCounter(this, netKey, targetCycle, today)
                    uiHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        ensureServiceRunning()
                        Toast.makeText(this, "تم تصفير عدّاد الدورة الحالية ✓", Toast.LENGTH_SHORT).show()
                        renderCurrentTab()
                    }
                }
            }
            .setNegativeButton("إلغاء", null)
        if (isAlreadyReset) {
            builder.setNeutralButton("إلغاء التصفير") { _, _ ->
                Store.clearCycleReset(this, netKey)
                Toast.makeText(this, "رجع العدّاد لحساب الدورة الكامل", Toast.LENGTH_SHORT).show()
                renderCurrentTab()
            }
        }
        builder.show()
    }

    private fun exportReport(netKey: String, fromOverride: LocalDate? = null, toOverride: LocalDate? = null) {
        if (io.isShutdown) return
        io.execute {
            val csv = Store.buildCsvReport(this, netKey, fromOverride, toOverride) { getAppMeta(it).label }
            uiHandler.post {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "WifiUsage Report - ${Store.alias(this@MainActivity, netKey)}")
                    putExtra(Intent.EXTRA_TEXT, csv)
                }
                startActivity(Intent.createChooser(share, "مشاركة التقرير"))
            }
        }
    }

    private fun confirmDialog(title: String, msg: String, onYes: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton("تأكيد") { _, _ -> onYes() }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun openAppInfo() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }
}
