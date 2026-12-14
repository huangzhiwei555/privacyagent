package com.privacy.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import com.privacy.agent.cloud.AgentResponse
import com.privacy.agent.service.AgentForegroundService
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 无障碍服务 —— 系统级截屏、手势执行、UI节点遍历
 * 通过AccessibilityService API实现对任意App的自动化操作
 */
class PrivacyAgentAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "PrivacyAgentA11y"
        private const val SCREENSHOT_TIMEOUT_MS = 15_000L
        private val APP_PACKAGE_ALIASES = mapOf(
            "隐私测试目标" to "com.privacy.demo.target",
            "privacydemotarget" to "com.privacy.demo.target",
            "个人AI小助手" to "com.privacy.agent",
            "privacyagent" to "com.privacy.agent",
            "微信" to "com.tencent.mm",
            "wechat" to "com.tencent.mm",
            "qq" to "com.tencent.mobileqq",
            "微博" to "com.sina.weibo",
            "淘宝" to "com.taobao.taobao",
            "淘宝闪购" to "com.taobao.taobao",
            "京东" to "com.jingdong.app.mall",
            "京东秒送" to "com.jingdong.app.mall",
            "拼多多" to "com.xunmeng.pinduoduo",
            "小红书" to "com.xingin.xhs",
            "豆瓣" to "com.douban.frodo",
            "知乎" to "com.zhihu.android",
            "高德地图" to "com.autonavi.minimap",
            "百度地图" to "com.baidu.BaiduMap",
            "美团" to "com.sankuai.meituan",
            "大众点评" to "com.dianping.v1",
            "饿了么" to "me.ele",
            "携程" to "ctrip.android.view",
            "铁路12306" to "com.MobileTicket",
            "12306" to "com.MobileTicket",
            "去哪儿" to "com.Qunar",
            "去哪儿旅行" to "com.Qunar",
            "滴滴出行" to "com.sdu.didi.psnger",
            "bilibili" to "tv.danmaku.bili",
            "哔哩哔哩" to "tv.danmaku.bili",
            "抖音" to "com.ss.android.ugc.aweme",
            "快手" to "com.smile.gifmaker",
            "腾讯视频" to "com.tencent.qqlive",
            "爱奇艺" to "com.qiyi.video",
            "优酷视频" to "com.youku.phone",
            "网易云音乐" to "com.netease.cloudmusic",
            "qq音乐" to "com.tencent.qqmusic",
            "飞书" to "com.ss.android.lark",
            "豆包" to "com.larus.nova",
            "设置" to "com.android.settings",
            "settings" to "com.android.settings",
            "chrome" to "com.android.chrome",
            "googlechrome" to "com.android.chrome",
            "gmail" to "com.google.android.gm",
            "googlemaps" to "com.google.android.apps.maps",
            "googleplaystore" to "com.android.vending"
        )

        /** 单例引用，供其他模块调用 */
        var instance: PrivacyAgentAccessibilityService? = null
            private set
    }

    /** 当前前台应用包名 */
    var currentPackage: String = ""
        private set

    private var progressOverlayView: View? = null
    private var borderOverlayView: View? = null
    private var progressMessageView: TextView? = null
    private var progressPauseView: TextView? = null
    private var lastProgressMessage: String = ""
    private var lastPaused: Boolean = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.packageName?.toString()?.let { currentPackage = it }
    }

    override fun onInterrupt() {
        Log.w(TAG, "accessibility service interrupted by system")
        hideProgressOverlay()
        instance = null
    }

    override fun onDestroy() {
        hideProgressOverlay()
        instance = null
        super.onDestroy()
    }

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun showProgressOverlay(message: String, paused: Boolean = false) {
        mainExecutor.execute {
            val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            lastProgressMessage = message
            lastPaused = paused
            val existing = progressOverlayView
            if (existing != null) {
                progressMessageView?.text = message
                progressPauseView?.text = if (paused) "继续" else "暂停"
                ensureBorderOverlay(windowManager)
                return@execute
            }

            ensureBorderOverlay(windowManager)

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(12), dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(Color.WHITE)
                    setStroke(dp(1), Color.rgb(226, 232, 240))
                }
                elevation = 12f
            }

            val icon = TextView(this).apply {
                text = "i"
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(99, 102, 241))
                }
            }
            card.addView(icon, LinearLayout.LayoutParams(dp(32), dp(32)))

            val textColumn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, dp(10), 0)
            }
            textColumn.addView(TextView(this).apply {
                text = "个人AI小助手"
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(Color.rgb(17, 24, 39))
            })
            progressMessageView = TextView(this).apply {
                text = message
                textSize = 13f
                setTextColor(Color.rgb(71, 85, 105))
                maxLines = 2
            }
            textColumn.addView(progressMessageView)
            card.addView(textColumn, LinearLayout.LayoutParams(0, WindowManager.LayoutParams.WRAP_CONTENT, 1f))

            progressPauseView = actionText(if (paused) "继续" else "暂停").apply {
                contentDescription = "暂停或继续个人AI小助手任务"
                setOnClickListener { AgentForegroundService.instance?.togglePause() }
            }
            card.addView(progressPauseView, LinearLayout.LayoutParams(dp(58), dp(44)))

            val stopView = actionText("停止").apply {
                contentDescription = "停止个人AI小助手任务"
                setTextColor(Color.rgb(185, 28, 28))
                setOnClickListener {
                    isEnabled = false
                    text = "停止中"
                    hideProgressOverlay()
                    val service = AgentForegroundService.instance
                    if (service != null) {
                        service.stopAgent()
                    } else {
                        AgentForegroundService.stopTask(applicationContext)
                    }
                }
            }
            card.addView(stopView, LinearLayout.LayoutParams(dp(58), dp(44)))

            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), 0, dp(16), dp(36))
                addView(card, LinearLayout.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT
                ))
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }

            runCatching {
                windowManager.addView(root, params)
                progressOverlayView = root
            }.onFailure {
                Log.w(TAG, "show progress overlay failed: ${it.message}")
            }
        }
    }

    fun hideProgressOverlay() {
        mainExecutor.execute {
            val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            progressOverlayView?.let { view ->
                runCatching { windowManager.removeView(view) }
                    .onFailure { Log.w(TAG, "hide progress overlay failed: ${it.message}") }
            }
            borderOverlayView?.let { border ->
                runCatching { windowManager.removeView(border) }
                    .onFailure { Log.w(TAG, "hide border overlay failed: ${it.message}") }
            }
            progressOverlayView = null
            borderOverlayView = null
            progressMessageView = null
            progressPauseView = null
        }
    }

    private suspend fun <T> runWithoutOverlays(block: suspend () -> T): T {
        val hadOverlay = progressOverlayView != null || borderOverlayView != null
        val message = lastProgressMessage
        val paused = lastPaused
        if (hadOverlay) {
            hideProgressOverlay()
            delay(140)
        }
        try {
            return block()
        } finally {
            if (hadOverlay && message.isNotBlank()) {
                showProgressOverlay(message, paused)
            }
        }
    }

    suspend fun takeScreenshotWithoutOverlaysAsync(): Bitmap? {
        return runWithoutOverlays {
            takeScreenshotAsync()
        }
    }

    private fun ensureBorderOverlay(windowManager: WindowManager) {
        if (borderOverlayView != null) return
        val border = RainbowBorderView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        runCatching {
            windowManager.addView(border, params)
            borderOverlayView = border
        }.onFailure {
            Log.w(TAG, "show border overlay failed: ${it.message}")
        }
    }

    private fun actionText(label: String): TextView {
        return TextView(this).apply {
            text = label
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(17, 24, 39))
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.rgb(248, 250, 252))
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /**
     * 截屏（API 30+）
     * @return 截图Bitmap，失败返回null
     */
    suspend fun takeScreenshotAsync(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        return withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                takeScreenshot(
                    android.view.Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(result: ScreenshotResult) {
                            val bitmap = Bitmap.wrapHardwareBuffer(
                                result.hardwareBuffer, result.colorSpace
                            )?.copy(Bitmap.Config.ARGB_8888, true)
                            result.hardwareBuffer.close()
                            if (cont.isActive) cont.resume(bitmap)
                        }
                        override fun onFailure(errorCode: Int) {
                            Log.w(TAG, "takeScreenshot failed errorCode=$errorCode")
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            }
        }.also { bitmap ->
            if (bitmap == null) {
                Log.w(TAG, "takeScreenshot returned null (timeout=${SCREENSHOT_TIMEOUT_MS}ms or failure)")
            }
        }
    }

    /**
     * 执行云端返回的动作指令
     */
    suspend fun executeAction(response: AgentResponse): Boolean {
        Log.i(TAG, "executeAction action=${response.actionType} coords=${response.targetCoords} direction=${response.swipeDirection} package=$currentPackage")
        return runWithoutOverlays {
            when (response.actionType) {
                "tap" -> {
                    val (x, y) = response.targetCoords ?: return@runWithoutOverlays false
                    performTap(x.toFloat(), y.toFloat())
                }
                "double_tap" -> {
                    val (x, y) = response.targetCoords ?: return@runWithoutOverlays false
                    performTap(x.toFloat(), y.toFloat()) && performTap(x.toFloat(), y.toFloat())
                }
                "long_press" -> {
                    val (x, y) = response.targetCoords ?: return@runWithoutOverlays false
                    performLongPress(x.toFloat(), y.toFloat())
                }
                "input" -> {
                    val text = response.inputText ?: return@runWithoutOverlays false
                    val coords = response.targetCoords
                    performInput(text, coords)
                }
                "swipe" -> {
                    val (x, y) = response.targetCoords ?: return@runWithoutOverlays false
                    performSwipe(x.toFloat(), y.toFloat(), response.swipeDirection ?: "up")
                }
                "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                "launch" -> performLaunch(response.appName)
                else -> true
            }
        }
    }

    private fun performLaunch(appName: String?): Boolean {
        val target = appName?.trim().orEmpty()
        if (target.isBlank()) return false

        val packageName = resolvePackageName(target)
        Log.i(TAG, "launch resolving app=$target package=$packageName")

        val intent = buildLaunchIntent(packageName) ?: run {
            Log.w(TAG, "launch failed: package not found for app=$target package=$packageName")
            return false
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            startActivity(intent)
            true
        }.getOrElse {
            Log.w(TAG, "launch failed: ${it.message}")
            false
        }
    }

    private fun resolvePackageName(appName: String): String {
        val target = appName.trim()
        if (target.contains(".")) return target

        val normalized = normalizeAppName(target)
        APP_PACKAGE_ALIASES[normalized]?.let { return it }

        return findPackageByLabel(target)
    }

    private fun buildLaunchIntent(packageName: String): Intent? {
        packageManager.getLaunchIntentForPackage(packageName)?.let { return it }

        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(packageName)
        }
        val resolved = packageManager.queryIntentActivities(launcherIntent, 0)
            .firstOrNull()
            ?: return null
        return Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setClassName(resolved.activityInfo.packageName, resolved.activityInfo.name)
        }
    }

    private fun findPackageByLabel(label: String): String {
        val normalizedLabel = normalizeAppName(label)
        return runCatching {
            packageManager.getInstalledApplications(0)
                .firstOrNull { appInfo ->
                    val appLabel = packageManager.getApplicationLabel(appInfo).toString()
                    normalizeAppName(appLabel).contains(normalizedLabel, ignoreCase = true) ||
                        normalizedLabel.contains(normalizeAppName(appLabel), ignoreCase = true)
                }
                ?.packageName
        }.getOrNull() ?: label
    }

    private fun normalizeAppName(name: String): String {
        return name.trim()
            .lowercase()
            .replace(" ", "")
            .replace("-", "")
            .replace("_", "")
            .replace("：", ":")
    }

    /** 模拟点击 */
    private suspend fun performTap(x: Float, y: Float): Boolean {
        val (clampedX, clampedY) = clampToScreen(x, y)
        showClickEffect(clampedX.toInt(), clampedY.toInt())
        if (performNodeClickAt(clampedX.toInt(), clampedY.toInt())) {
            Log.i(TAG, "tap handled by ACTION_CLICK at ($clampedX, $clampedY)")
            return true
        }

        val path = Path().apply { moveTo(clampedX, clampedY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
            .build()
        val success = dispatchGestureAsync(gesture)
        Log.i(TAG, "tap handled by gesture at ($clampedX, $clampedY), success=$success")
        return success
    }

    private fun clampToScreen(x: Float, y: Float): Pair<Float, Float> {
        val metrics = resources.displayMetrics
        val maxX = (metrics.widthPixels - 1).coerceAtLeast(0).toFloat()
        val maxY = (metrics.heightPixels - 1).coerceAtLeast(0).toFloat()
        return x.coerceIn(0f, maxX) to y.coerceIn(0f, maxY)
    }

    private fun showClickEffect(x: Int, y: Int) {
        mainExecutor.execute {
            val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            val size = 96
            val effectView = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.argb(72, 33, 150, 243))
                    setStroke(8, Color.argb(230, 255, 235, 59))
                }
                scaleX = 0.6f
                scaleY = 0.6f
                alpha = 0.95f
            }
            val params = WindowManager.LayoutParams(
                size,
                size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                this.x = x - size / 2
                this.y = y - size / 2
            }

            runCatching { windowManager.addView(effectView, params) }
                .onFailure { Log.w(TAG, "show click effect failed: ${it.message}") }
            effectView.animate()
                .scaleX(1.5f)
                .scaleY(1.5f)
                .alpha(0f)
                .setDuration(420L)
                .start()
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching { windowManager.removeView(effectView) }
            }, 460L)
        }
    }

    private fun performNodeClickAt(x: Int, y: Int): Boolean {
        val root = rootInActiveWindow ?: return false
        return try {
            val node = findClickableNodeAt(root, x, y) ?: return false
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } finally {
            root.recycle()
        }
    }

    private fun findClickableNodeAt(
        node: AccessibilityNodeInfo,
        x: Int,
        y: Int
    ): AccessibilityNodeInfo? {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (!bounds.contains(x, y)) return null

        var best: AccessibilityNodeInfo? = null
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val candidate = findClickableNodeAt(child, x, y)
            if (candidate != null) {
                if (best != null && best != candidate) {
                    runCatching { best?.recycle() }
                }
                best = candidate
            } else {
                child.recycle()
            }
        }

        return best ?: if (node.isClickable) node else null
    }

    /** 模拟长按 */
    private suspend fun performLongPress(x: Float, y: Float): Boolean {
        val (clampedX, clampedY) = clampToScreen(x, y)
        val path = Path().apply { moveTo(clampedX, clampedY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 650))
            .build()
        return dispatchGestureAsync(gesture)
    }

    /** 模拟滑动 */
    private suspend fun performSwipe(startX: Float, startY: Float, direction: String): Boolean {
        val (clampedStartX, clampedStartY) = clampToScreen(startX, startY)
        val distance = 500f
        val (endX, endY) = when (direction) {
            "up" -> clampedStartX to (clampedStartY - distance)
            "down" -> clampedStartX to (clampedStartY + distance)
            "left" -> (clampedStartX - distance) to clampedStartY
            "right" -> (clampedStartX + distance) to clampedStartY
            else -> clampedStartX to (clampedStartY - distance)
        }
        val (clampedEndX, clampedEndY) = clampToScreen(endX, endY)
        val path = Path().apply {
            moveTo(clampedStartX, clampedStartY)
            lineTo(clampedEndX, clampedEndY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 300))
            .build()
        return dispatchGestureAsync(gesture)
    }

    /** 在目标或当前输入框中输入文本 */
    private suspend fun performInput(text: String, coords: Pair<Int, Int>?): Boolean {
        val root = rootInActiveWindow ?: return false

        val editNode = if (coords != null) {
            findEditableNodeAt(root, coords.first, coords.second)
        } else {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
                ?: findEditableNode(root)
        }

        if (coords != null) {
            performTap(coords.first.toFloat(), coords.second.toFloat())
            delay(250)
        }

        val target = editNode
            ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: rootInActiveWindow?.let { findEditableNode(it) }

        if (target != null) {
            val args = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val success = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            Log.i(TAG, "input handled by ACTION_SET_TEXT success=$success textLength=${text.length}")
            return success
        }
        Log.w(TAG, "input failed: no editable node found")
        return false
    }

    /** 递归查找可编辑节点 */
    private fun findEditableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findEditableNode(child)
            if (result != null) return result
        }
        return null
    }

    private fun findEditableNodeAt(
        node: AccessibilityNodeInfo,
        x: Int,
        y: Int
    ): AccessibilityNodeInfo? {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (!bounds.contains(x, y)) return null

        var best: AccessibilityNodeInfo? = null
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val candidate = findEditableNodeAt(child, x, y)
            if (candidate != null) {
                best = candidate
            }
        }
        return best ?: if (node.isEditable) node else null
    }

    /** 异步执行手势 */
    private suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean {
        return suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!dispatched && cont.isActive) cont.resume(false)
        }
    }

    /** 获取当前界面所有UI节点信息 */
    fun getUIElements(): List<UIElement> {
        val root = rootInActiveWindow ?: return emptyList()
        val elements = mutableListOf<UIElement>()
        traverseNodes(root, elements)
        return elements
    }

    private fun traverseNodes(node: AccessibilityNodeInfo, list: MutableList<UIElement>) {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.width() > 0 && bounds.height() > 0) {
            list.add(UIElement(
                text = node.text?.toString() ?: "",
                contentDescription = node.contentDescription?.toString() ?: "",
                className = node.className?.toString() ?: "",
                resourceId = node.viewIdResourceName ?: "",
                bounds = bounds,
                isClickable = node.isClickable,
                isEditable = node.isEditable
            ))
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { traverseNodes(it, list) }
        }
    }

    /** UI元素数据类 */
    data class UIElement(
        val text: String,
        val contentDescription: String,
        val className: String,
        val resourceId: String,
        val bounds: Rect,
        val isClickable: Boolean,
        val isEditable: Boolean
    )

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    private class RainbowBorderView(context: android.content.Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 12f
        }
        private val colors = intArrayOf(
            Color.rgb(34, 197, 94),
            Color.rgb(20, 184, 166),
            Color.rgb(59, 130, 246),
            Color.rgb(168, 85, 247),
            Color.rgb(244, 63, 94)
        )

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val inset = paint.strokeWidth / 2f
            val rect = android.graphics.RectF(inset, inset, width - inset, height - inset)
            val segment = height / colors.size.toFloat()
            colors.forEachIndexed { index, color ->
                paint.color = color
                canvas.drawLine(inset, segment * index, inset, segment * (index + 1), paint)
                canvas.drawLine(width - inset, segment * index, width - inset, segment * (index + 1), paint)
            }
            paint.color = Color.rgb(34, 197, 94)
            canvas.drawLine(rect.left, rect.top, rect.right, rect.top, paint)
            paint.color = Color.rgb(244, 63, 94)
            canvas.drawLine(rect.left, rect.bottom, rect.right, rect.bottom, paint)
        }
    }
}
