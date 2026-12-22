package com.personal.nova.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.TextView
import com.personal.nova.core.AssistantState
import com.personal.nova.core.AssistantState.Phase
import com.personal.nova.nlu.Fuzzy
import com.personal.nova.nlu.ScreenMove
import com.personal.nova.voice.AssistantService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Nova's hands: taps, scrolls and types in other apps. It only looks at the screen when a command needs it. */
class ScreenControl : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var pill: TextView? = null

    override fun onServiceConnected() {
        instance = this
        scope.launch {
            combine(AssistantState.phase, AssistantState.hearing) { phase, words ->
                when (phase) {
                    Phase.LISTENING -> words.ifBlank { "Listening…" }
                    Phase.THINKING -> "Working on it…"
                    else -> null
                }
            }.collect(::showPill)
        }
        AssistantService.startIfWanted(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        showPill(null)
        scope.cancel()
        instance = null
        super.onDestroy()
    }

    fun move(move: ScreenMove): Boolean = when (move) {
        ScreenMove.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
        ScreenMove.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
        ScreenMove.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        ScreenMove.LOCK -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        ScreenMove.SCREENSHOT -> performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        ScreenMove.NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        ScreenMove.QUICK_SETTINGS -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        ScreenMove.SCROLL_DOWN -> swipe(0.5f, 0.72f, 0.5f, 0.28f)
        ScreenMove.SCROLL_UP -> swipe(0.5f, 0.28f, 0.5f, 0.72f)
        ScreenMove.SWIPE_LEFT -> swipe(0.85f, 0.5f, 0.15f, 0.5f)
        ScreenMove.SWIPE_RIGHT -> swipe(0.15f, 0.5f, 0.85f, 0.5f)
    }

    /** Taps whatever is labelled [label]. Returns the label that was tapped, or null when nothing matched. */
    fun tap(label: String): String? {
        val best = nodes().filter { it.isVisibleToUser }.flatMap { node -> labels(node).map { it to node } }
            .map { (text, node) -> Triple(Fuzzy.score(label, text), text, node) }
            .filter { it.first >= 0.78 }
            // Prefer the closest name, then the shortest, so "send" picks "Send" over "Send feedback".
            .sortedWith(compareByDescending<Triple<Double, String, AccessibilityNodeInfo>> { it.first }.thenBy { it.second.length })
            .firstOrNull() ?: return null
        return best.second.takeIf { click(best.third) }
    }

    /** The words on screen from top to bottom, for reading out. */
    fun words(): String = nodes().filter { it.isVisibleToUser && !it.isPassword }.mapNotNull { node -> labels(node).firstOrNull()?.trim() }
        .distinct().joinToString(". ").let { if (it.length > 1_200) it.take(1_200).substringBeforeLast(' ') + ". And more further down" else it }

    /** Null on success, otherwise the reason it could not type. */
    fun type(text: String): String? {
        val all = nodes()
        val field = all.firstOrNull { it.isEditable && it.isFocused } ?: all.firstOrNull { it.isEditable && it.isVisibleToUser }
            ?: return "I can't see anywhere to type."
        if (field.isPassword) return "I won't type into password boxes."
        val existing = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
        val value = if (existing.isBlank()) text else "${existing.trimEnd()} $text"
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        return if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) null else "This app wouldn't let me type there."
    }

    /** Waits for one of [options] to appear with exactly that text, and taps it. */
    fun tapExactly(vararg options: String, timeoutMs: Long = 4_000, scroll: Boolean = false, inside: String? = null): Boolean {
        val wanted = options.map(::plain)
        fun find(): AccessibilityNodeInfo? {
            if (inside != null && root()?.packageName?.toString() != inside) return null
            val all = nodes().filter { it.isVisibleToUser }
            return wanted.firstNotNullOfOrNull { want -> all.firstOrNull { node -> labels(node).any { plain(it) == want } } }
        }
        val node = waitFor(timeoutMs, scroll) { find()?.takeIf(::settled) } ?: return false
        return click(node)
    }

    /** Taps a row that leads to another app's page, and tries again if the page wasn't ready for the first tap. */
    fun tapThrough(vararg options: String): Boolean {
        repeat(3) { attempt ->
            val before = root()?.packageName
            if (!tapExactly(*options, timeoutMs = if (attempt == 0) 8_000 else 1_500, scroll = true)) return false
            if (waitFor(2_500, scroll = false) { root()?.packageName?.takeIf { it != before } } != null) return true
        }
        return false
    }

    /** False while the page is still sliding into place, when taps land on nothing. */
    private fun settled(node: AccessibilityNodeInfo): Boolean {
        val before = Rect().also(node::getBoundsInScreen)
        Thread.sleep(250)
        return node.refresh() && Rect().also(node::getBoundsInScreen) == before
    }

    /**
     * Finds the switch belonging to a label and sets it. Returns whether the switch ended up as asked,
     * or null when there was no such switch.
     */
    fun flip(on: Boolean, vararg options: String, timeoutMs: Long = 9_000, scroll: Boolean = true): Boolean? {
        val wanted = options.map(::plain)
        fun find(): AccessibilityNodeInfo? {
            val all = nodes().filter { it.isVisibleToUser }
            for (want in wanted) for (node in all) {
                if (labels(node).none { plain(it).let { l -> l == want || l.startsWith("$want ") || l.endsWith(" $want") } }) continue
                var row: AccessibilityNodeInfo? = node
                repeat(4) {
                    row?.let { r -> tree(r).filter { it.isCheckable }.toList().singleOrNull()?.let { return it } }
                    row = row?.parent
                }
            }
            return null
        }
        repeat(2) {
            val switch = waitFor(timeoutMs, scroll) { find()?.takeIf(::settled) } ?: return null
            if (switch.isChecked == on) return true
            if (!click(switch)) return false
            if (waitFor(4_000, scroll = false) { find()?.takeIf { it.isChecked == on } } != null) return true
        }
        return false
    }

    private fun <T> waitFor(timeoutMs: Long, scroll: Boolean, look: () -> T?): T? {
        val end = System.currentTimeMillis() + timeoutMs
        // Give the page time to load. Scrolling too early moves past what we came for.
        var nextScroll = System.currentTimeMillis() + 3_500
        var hiddenSince = 0L
        while (System.currentTimeMillis() < end) {
            look()?.let { return it }
            // No point waiting for a page that Android won't show us.
            if (!hiddenByAndroid()) hiddenSince = 0 else if (hiddenSince == 0L) hiddenSince = System.currentTimeMillis()
            else if (System.currentTimeMillis() - hiddenSince > 2_000) return null
            if (scroll && System.currentTimeMillis() > nextScroll) {
                nodes().firstOrNull { it.isScrollable && it.isVisibleToUser }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                nextScroll = System.currentTimeMillis() + 900
            }
            Thread.sleep(200)
        }
        return null
    }

    private fun click(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        val box = Rect().also(node::getBoundsInScreen)
        if (box.isEmpty) return false
        return gesture(Path().apply { moveTo(box.exactCenterX(), box.exactCenterY()) }, 60)
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        val size = resources.displayMetrics
        return gesture(Path().apply {
            moveTo(size.widthPixels * x1, size.heightPixels * y1)
            lineTo(size.widthPixels * x2, size.heightPixels * y2)
        }, 280)
    }

    private fun gesture(path: Path, ms: Long) =
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build(), null, null)

    /** Android hides the contents of sensitive pages, such as app permissions, from everything but disability tools. */
    fun hiddenByAndroid(): Boolean = windows.firstOrNull { it.isFocused && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.let { it.root == null } == true

    fun closeShade() {
        if (Build.VERSION.SDK_INT >= 31) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE) else performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun nodes(): List<AccessibilityNodeInfo> = root()?.let { tree(it).toList() }.orEmpty()

    /** The window the user is looking at. Asking Android for "the active window" can return Nova's own pill instead. */
    private fun root(): AccessibilityNodeInfo? {
        val others = windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        val window = others.firstOrNull { it.isFocused } ?: others.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
        return window?.root ?: rootInActiveWindow
    }

    private fun tree(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            yield(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
    }

    private fun labels(node: AccessibilityNodeInfo) = listOfNotNull(node.text?.toString(), node.contentDescription?.toString()).filter { it.isNotBlank() }

    /** Settings screens use curly quotes and special hyphens. */
    private fun plain(s: String) = s.lowercase().replace('\u2019', '\'').replace(Regex("[\u2010-\u2015-]"), "-").replace('\u00A0', ' ').trim().trimEnd('.')

    private fun showPill(text: String?) {
        val windows = getSystemService(WindowManager::class.java)
        if (text == null) {
            pill?.let { runCatching { windows.removeView(it) } }
            pill = null
            return
        }
        pill?.let { it.text = text; return }
        val dp = resources.displayMetrics.density
        val view = TextView(this).apply {
            this.text = text
            textSize = 17f
            maxLines = 3
            setTextColor(Color.WHITE)
            setPadding((22 * dp).toInt(), (13 * dp).toInt(), (22 * dp).toInt(), (13 * dp).toInt())
            background = GradientDrawable().apply { setColor(Color.rgb(24, 28, 34)); cornerRadius = 26 * dp }
            maxWidth = (resources.displayMetrics.widthPixels * 0.88f).toInt()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = (96 * dp).toInt() }
        if (runCatching { windows.addView(view, params) }.isSuccess) pill = view
    }

    companion object {
        /** Set while the user has screen control switched on. */
        @Volatile var instance: ScreenControl? = null
            private set

        fun enabledInSettings(context: Context): Boolean {
            val me = ComponentName(context, ScreenControl::class.java)
            return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                .split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
