package uclip.app

import android.app.*
import android.content.*
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.TextUtils
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

class OverlayService : Service() {
    companion object {
        val running = MutableStateFlow(false)
        private const val STOP = "uclip.app.STOP_OVERLAY"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private val prefs by lazy { getSharedPreferences("overlay", MODE_PRIVATE) }
    private val history get() = (application as UClipApp).history
    private lateinit var frame: FrameLayout
    private lateinit var params: WindowManager.LayoutParams
    private var attached = false
    private var expanded = false
    private var right = true
    private var fraction = .45f
    private var clips = emptyList<Clip>()
    private var list: ListView? = null
    private val ops by lazy { getSystemService(AppOpsManager::class.java) }
    private val permissionChange = AppOpsManager.OnOpChangedListener { _, _ ->
        scope.launch { if (!Settings.canDrawOverlays(this@OverlayService)) disable() }
    }
    private val lockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) detach() else showIfUnlocked()
        }
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
    @Suppress("DEPRECATION")
    private fun bounds(): Point {
        val size = Point()
        wm.defaultDisplay.getSize(size)
        if (attached) {
            val visible = Rect()
            frame.getWindowVisibleDisplayFrame(visible)
            if (!visible.isEmpty) {
                size.x = minOf(size.x, visible.width())
                size.y = minOf(size.y, visible.height())
            }
        }
        return size
    }
    private fun background(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel("overlay", "悬浮图标", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, OverlayService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, "overlay").setSmallIcon(R.drawable.ic_uclip)
            .setContentTitle("UClip 悬浮图标已开启").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "关闭悬浮图标", stop).build()).build())
        right = prefs.getBoolean("right", true)
        fraction = prefs.getFloat("height", .45f)
        frame = FrameLayout(this).apply { accessibilityPaneTitle = "UClip 悬浮图标" }
        params = WindowManager.LayoutParams(dp(48), dp(48), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            title = "UClip 悬浮图标"
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        frame.setOnTouchListener { _, event ->
            if (expanded && event.action == MotionEvent.ACTION_OUTSIDE) collapse()
            false
        }
        var lastArea = Point()
        frame.viewTreeObserver.addOnGlobalLayoutListener {
            val area = bounds()
            if (attached && area != lastArea) {
                lastArea = area
                if (expanded) refreshList() else place()
            }
        }
        val lockEvents = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(lockReceiver, lockEvents, RECEIVER_NOT_EXPORTED)
        else registerReceiver(lockReceiver, lockEvents)
        ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, packageName, permissionChange)
        scope.launch {
            history.changes.collect { clips = it; if (expanded) refreshList() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || !Settings.canDrawOverlays(this) || !prefs.getBoolean("enabled", false)) disable()
        else { showIfUnlocked(); running.value = true }
        return START_NOT_STICKY
    }

    private fun showIfUnlocked() {
        if (attached || getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        collapse()
        try { wm.addView(frame, params); attached = true }
        catch (_: WindowManager.BadTokenException) { disable() }
        catch (_: SecurityException) { disable() }
    }

    private fun place() {
        val area = bounds()
        params.x = if (right) (area.x - params.width).coerceAtLeast(0) else 0
        params.y = ((area.y - dp(48)).coerceAtLeast(0) * fraction).roundToInt()
            .coerceIn(0, (area.y - params.height).coerceAtLeast(0))
        if (attached) wm.updateViewLayout(frame, params)
    }

    private fun dock(onRight: Boolean) {
        right = onRight
        prefs.edit().putBoolean("right", right).putFloat("height", fraction).apply()
        place()
    }

    private fun collapse() {
        expanded = false
        list = null
        frame.removeAllViews()
        frame.background = null
        params.width = dp(48)
        params.height = dp(48)
        val icon = ImageButton(this).apply {
            setImageResource(R.drawable.ic_uclip)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = null
            contentDescription = "UClip，展开最近记录"
            setOnClickListener { expand() }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(android.R.id.button1, "移到左侧"))
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(android.R.id.button2, "移到右侧"))
                }
                override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                    if (action == android.R.id.button1 || action == android.R.id.button2) {
                        dock(action == android.R.id.button2); return true
                    }
                    return super.performAccessibilityAction(host, action, args)
                }
            }
        }
        var startX = 0f
        var startY = 0f
        var originX = 0
        var originY = 0
        var dragging = false
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        icon.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX; startY = event.rawY
                    originX = params.x; originY = params.y; dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (abs(dx) > slop || abs(dy) > slop) dragging = true
                    if (dragging) {
                        val area = bounds()
                        params.x = (originX + dx.roundToInt()).coerceIn(0, (area.x - params.width).coerceAtLeast(0))
                        params.y = (originY + dy.roundToInt()).coerceIn(0, (area.y - params.height).coerceAtLeast(0))
                        wm.updateViewLayout(frame, params)
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) {
                    val area = bounds()
                    fraction = params.y.toFloat() / (area.y - params.height).coerceAtLeast(1)
                    dock(params.x + params.width / 2 >= area.x / 2)
                } else view.performClick()
                MotionEvent.ACTION_CANCEL -> place()
            }
            true
        }
        frame.addView(icon)
        place()
    }

    private fun expand() {
        expanded = true
        frame.removeAllViews()
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val fg = Color.parseColor(if (dark) "#edf0e9" else "#293025")
        frame.background = background(Color.parseColor(if (dark) "#191d1a" else "#fcfcf8"), 12).apply {
            setStroke(dp(1), Color.parseColor(if (dark) "#65715f" else "#b6c1af"))
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), dp(6)) }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply { text = "最近记录"; textSize = 17f; setTextColor(fg) },
            LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "收起"
            minHeight = dp(48)
            setTextColor(Color.parseColor(if (dark) "#b5cda3" else "#45623b"))
            setOnClickListener { collapse() }
        })
        column.addView(header)
        list = ListView(this).also { view ->
            column.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
            view.setOnItemClickListener { _, _, position, _ ->
                val selected = view.adapter?.getItem(position) as? Clip ?: return@setOnItemClickListener
                scope.launch {
                    val clip = withContext(Dispatchers.IO) { history.find(selected.id) }
                    if (clip == null) return@launch
                    try {
                        copyText(clip.text, clip.sensitive)
                        collapse()
                        if (Build.VERSION.SDK_INT < 33) Toast.makeText(this@OverlayService, "已复制", Toast.LENGTH_SHORT).show()
                    } catch (_: RuntimeException) { Toast.makeText(this@OverlayService, "复制失败，请重试", Toast.LENGTH_SHORT).show() }
                }
            }
        }
        frame.addView(column)
        refreshList()
        place()
    }

    private fun refreshList() {
        val view = list ?: return
        val data = clips
        view.adapter = object : BaseAdapter() {
            override fun getCount() = data.size.coerceAtLeast(1)
            override fun getItem(position: Int) = data.getOrNull(position)
            override fun getItemId(position: Int) = position.toLong()
            override fun isEnabled(position: Int) = data.isNotEmpty()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val clip = getItem(position)
                return ((recycled as? TextView) ?: TextView(this@OverlayService)).apply {
                    setTextColor(if (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
                        Color.rgb(237,240,233) else Color.rgb(41,48,37))
                    text = when { clip == null -> "从分享菜单保存第一条文字"; clip.sensitive -> "敏感内容"; else -> clip.text }
                    textSize = 16f; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; minHeight = dp(48)
                    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(4), dp(4), dp(4))
                }
            }
        }
        val area = bounds()
        params.width = dp(300).coerceAtMost(area.x)
        params.height = dp(60 + 52 * data.size.coerceIn(1, 5)).coerceAtMost((area.y * .8f).toInt())
        place()
    }

    private fun detach() {
        if (attached) { wm.removeViewImmediate(frame); attached = false }
        expanded = false
        list = null
    }
    private fun disable() { prefs.edit().putBoolean("enabled", false).apply(); stopSelf() }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (expanded) expand() else collapse()
    }
    override fun onDestroy() {
        scope.cancel()
        ops.stopWatchingMode(permissionChange)
        unregisterReceiver(lockReceiver)
        detach()
        running.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
