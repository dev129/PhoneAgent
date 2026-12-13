package com.dev129.phoneagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * L1: device I/O. Reads the screen and performs actions. It never talks to the network;
 * the agent loop calls it, and the loop runs everything through SafetyGate first.
 */
class AgentAccessibilityService : AccessibilityService() {

    @Volatile
    private var lastEventAt = 0L
    private val shotExecutor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        PhoneAgentApp.instance.log.add(AgentLog.Kind.SYSTEM, "Accessibility service connected.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastEventAt = SystemClock.uptimeMillis()
        // Runs on the app's main thread for every screen change: an error here must never close the app.
        try {
            if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                maybeTurnOffFor(event.packageName?.toString())
            }
        } catch (e: Throwable) {
            PhoneAgentApp.instance.crashLog.caught("accessibility event", e)
        }
    }

    /**
     * Some apps (IRCTC) refuse login while any accessibility service is on. If one comes to the
     * front while no task is running, turn ourselves off and offer "Turn back on".
     */
    private fun maybeTurnOffFor(pkg: String?) {
        val app = PhoneAgentApp.instance
        val s = app.settings
        if (!Blockers.shouldAutoOff(pkg, s.extraBlockerSet, s.autoOffForBlockers, app.agent.running)) return
        val b = Blockers.find(pkg, s.extraBlockerSet) ?: return
        app.log.add(AgentLog.Kind.SYSTEM, "${b.label} is open, so PhoneAgent turned itself off for it.")
        app.notifier.turnedOff(b.label, Reenable.canWriteSecureSettings(this))
        disableSelf()
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        PhoneAgentApp.instance.agent.stop("Accessibility service was turned off")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        shotExecutor.shutdownNow()
        super.onDestroy()
    }

    // ---------------- reading ----------------

    /** Waits until the UI has been quiet for [quietMs] (max [maxMs]). */
    fun waitForIdle(quietMs: Long = 450, maxMs: Long = 4000) {
        val start = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - start < maxMs) {
            if (SystemClock.uptimeMillis() - lastEventAt >= quietMs) return
            Thread.sleep(100)
        }
    }

    fun snapshot(): Screen? {
        var root: AccessibilityNodeInfo? = null
        for (i in 0 until 5) {
            root = rootInActiveWindow
            if (root != null) break
            Thread.sleep(200)
        }
        if (root == null) return null
        val keyboard = try {
            windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        } catch (e: Exception) {
            false
        }
        val (w, h) = displaySize()
        return ScreenReader.read(root, packageManager, w, h, keyboard)
    }

    /** True if a system window (e.g. a heads-up notification) currently shows something code-like. */
    fun systemWindowsShowCodes(): Boolean = try {
        windows.filter { it.type == AccessibilityWindowInfo.TYPE_SYSTEM }.any { win ->
            val sb = StringBuilder()
            win.root?.let { collectText(it, sb, 0) }
            SafetyGate.looksLikeCodeText(sb.toString())
        }
    } catch (e: Exception) {
        true // can't tell: assume yes, so no screenshot is taken
    }

    private fun collectText(n: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 30 || sb.length > 4000) return
        n.text?.let { sb.append(it).append(' ') }
        n.contentDescription?.let { sb.append(it).append(' ') }
        for (i in 0 until n.childCount) n.getChild(i)?.let { collectText(it, sb, depth + 1) }
    }

    @Suppress("DEPRECATION")
    private fun displaySize(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    sealed class Shot {
        class Ok(val base64Jpeg: String) : Shot()
        object Secure : Shot()
        class Failed(val why: String) : Shot()
    }

    /** Android 11+. Returns a downscaled JPEG, or Secure if the app blocks capture. */
    fun screenshot(maxWidth: Int = 720): Shot {
        if (Build.VERSION.SDK_INT < 30) return Shot.Failed("screenshots need Android 11+")
        val latch = CountDownLatch(1)
        var result: Shot = Shot.Failed("timeout")
        takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(s: ScreenshotResult) {
                result = try {
                    val hw = Bitmap.wrapHardwareBuffer(s.hardwareBuffer, s.colorSpace)
                    s.hardwareBuffer.close()
                    if (hw == null) {
                        Shot.Failed("no bitmap")
                    } else {
                        val sw = hw.copy(Bitmap.Config.ARGB_8888, false)
                        val scale = minOf(1f, maxWidth.toFloat() / sw.width)
                        val scaled = Bitmap.createScaledBitmap(
                            sw, (sw.width * scale).toInt(), (sw.height * scale).toInt(), true
                        )
                        val bos = ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, 70, bos)
                        Shot.Ok(Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP))
                    }
                } catch (e: Exception) {
                    Shot.Failed(e.toString())
                }
                latch.countDown()
            }

            override fun onFailure(errorCode: Int) {
                result = if (errorCode == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) Shot.Secure
                else Shot.Failed("error $errorCode")
                latch.countDown()
            }
        })
        latch.await(5, TimeUnit.SECONDS)
        return result
    }

    // ---------------- acting ----------------

    fun click(el: UiElement): Boolean {
        el.node.refresh()
        var n: AccessibilityNodeInfo? = el.node
        var hops = 0
        while (n != null && hops < 6) {
            if (n.isClickable && n.isEnabled) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            n = n.parent
            hops++
        }
        return tapXY(el.bounds.centerX(), el.bounds.centerY())
    }

    fun longPress(el: UiElement): Boolean {
        el.node.refresh()
        if (el.node.isLongClickable && el.node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true
        return tapXY(el.bounds.centerX(), el.bounds.centerY(), 700)
    }

    fun setText(el: UiElement, text: String): Boolean {
        el.node.refresh()
        el.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (el.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        // Some fields need a tap first.
        click(el)
        Thread.sleep(300)
        el.node.refresh()
        return el.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Presses the keyboard's Enter/Search/Go action on a field (Android 11+). */
    fun imeEnter(el: UiElement): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        el.node.refresh()
        return el.node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    fun scroll(el: UiElement?, direction: String, screenW: Int, screenH: Int): Boolean {
        if (el != null) {
            el.node.refresh()
            val target = findScrollable(el.node)
            if (target != null) {
                val action = if (direction == "down" || direction == "right")
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                if (target.performAction(action)) return true
            }
        }
        // Fallback: swipe in the middle of the screen. "down" = see content further down.
        val cx = screenW / 2
        val cy = screenH / 2
        val dy = (screenH * 0.3).toInt()
        val dx = (screenW * 0.35).toInt()
        return when (direction) {
            "down" -> swipe(cx, cy + dy, cx, cy - dy)
            "up" -> swipe(cx, cy - dy, cx, cy + dy)
            "right" -> swipe(cx + dx, cy, cx - dx, cy)
            else -> swipe(cx - dx, cy, cx + dx, cy)
        }
    }

    private fun findScrollable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = n
        var hops = 0
        while (cur != null && hops < 8) {
            if (cur.isScrollable) return cur
            cur = cur.parent
            hops++
        }
        return null
    }

    fun tapXY(x: Int, y: Int, durationMs: Long = 60): Boolean {
        val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return gesture(GestureDescription.StrokeDescription(p, 0, durationMs))
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 350): Boolean {
        val p = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        return gesture(GestureDescription.StrokeDescription(p, 0, durationMs))
    }

    private fun gesture(stroke: GestureDescription.StrokeDescription): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        val dispatched = dispatchGesture(
            GestureDescription.Builder().addStroke(stroke).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    ok = true; latch.countDown()
                }

                override fun onCancelled(g: GestureDescription?) {
                    latch.countDown()
                }
            },
            null
        )
        if (!dispatched) return false
        latch.await(3, TimeUnit.SECONDS)
        return ok
    }

    fun back() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun home() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun recents() = performGlobalAction(GLOBAL_ACTION_RECENTS)

    data class AppMatch(val label: String, val pkg: String)

    /** Finds a launchable app by its visible name ("Swiggy", "IRCTC Rail Connect", "whatsapp"). */
    fun findApp(name: String): AppMatch? {
        val q = name.trim().lowercase()
        if (q.isEmpty()) return null
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(intent, 0).map {
            AppMatch(it.loadLabel(packageManager).toString(), it.activityInfo.packageName)
        }.distinctBy { it.pkg }
        return apps.firstOrNull { it.label.lowercase() == q }
            ?: apps.firstOrNull { it.label.lowercase().startsWith(q) }
            ?: apps.firstOrNull { it.label.lowercase().contains(q) }
            ?: apps.firstOrNull { it.pkg.lowercase().contains(q.replace(" ", "")) }
    }

    fun launch(pkg: String): Boolean {
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        startActivity(i)
        return true
    }

    companion object {
        @Volatile
        var instance: AgentAccessibilityService? = null
            private set
    }
}
