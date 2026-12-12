package uclip.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as UClipApp
    private val device = UiDevice.getInstance(instrumentation)
    private val text = "UClip 检查 · ${System.currentTimeMillis()}\n  第二行保留空格"
    private fun item(selector: BySelector): UiObject2 =
        device.wait(Until.findObject(selector), 10000) ?: error("找不到 $selector")
    // A non-focusable overlay can be absent from UiAutomator's active hierarchy while the
    // keyboard is open. Tap its actual screen frame and verify the independent app pastes it.
    private fun overlayBounds(left: Boolean, expanded: Boolean = false): Rect {
        val window = Regex("""(?m)^  Window #\d+ Window\{[^\n]* UClip 悬浮图标\}:""")
        val frame = Regex("""\b(?:mFrame|frame)=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""")
        var last = Rect()
        var unchangedSince = 0L
        val deadline = SystemClock.uptimeMillis() + 6000
        while (SystemClock.uptimeMillis() < deadline) {
            val dump = device.executeShellCommand("dumpsys window windows")
            val start = window.find(dump)
            if (start != null) {
                val section = dump.substring(start.range.last).substringBefore("\n  Window #")
                val coords = frame.find(section)?.groupValues?.drop(1)?.map { it.toInt() }
                if (coords != null) {
                    val bounds = Rect(coords[0], coords[1], coords[2], coords[3])
                    val isLeft = bounds.left < device.displayWidth - bounds.right
                    val isPanel = bounds.width() > 100 * app.resources.displayMetrics.density
                    if (bounds != last) {
                        last = bounds
                        unchangedSince = SystemClock.uptimeMillis()
                    } else if (isPanel == expanded && isLeft == left &&
                        SystemClock.uptimeMillis() - unchangedSince >= 450) return bounds
                }
            }
            SystemClock.sleep(100)
        }
        error("悬浮窗口位置异常：$last，屏幕 ${device.displayWidth} × ${device.displayHeight}，左侧=$left，展开=$expanded")
    }

    private fun rotate(landscape: Boolean) {
        if (landscape) device.setOrientationLeft() else device.setOrientationNatural()
        val wanted = if (landscape) android.content.res.Configuration.ORIENTATION_LANDSCAPE
            else android.content.res.Configuration.ORIENTATION_PORTRAIT
        val deadline = SystemClock.uptimeMillis() + 5000
        while (app.resources.configuration.orientation != wanted && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(100)
        }
        assertEquals(wanted, app.resources.configuration.orientation)
        device.waitForIdle()
    }

    private fun open(intent: Intent) = app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    private fun share(body: String) = open(Intent(app, ShareActivity::class.java).apply {
        action = Intent.ACTION_SEND; type = "text/plain"; putExtra(Intent.EXTRA_TEXT, body)
    })

    @Test fun shareSearchOverlayAndPasteInAnotherApp() {
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        val prefs = app.getSharedPreferences("overlay", Context.MODE_PRIVATE)
        val wasEnabled = prefs.getBoolean("enabled", false)
        val permission = android.provider.Settings.canDrawOverlays(app)
        try {
            share("取消-$text")
            item(By.text("取消")).click()
            assertFalse(app.history.snapshot().any { it.text == "取消-$text" })
            share(text)
            item(By.text("保存"))
            device.setOrientationLeft()
            item(By.text("保存")).click()
            device.setOrientationNatural()
            open(Intent(app, MainActivity::class.java))
            val search = item(By.clazz("android.widget.EditText"))
            search.text = text.lineSequence().first()
            item(By.text(text))
            assertEquals(1, app.history.snapshot().count { it.text == text })
            val before = app.history.snapshot()
            device.executeShellCommand("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
            prefs.edit().putBoolean("enabled", true).commit()
            app.startForegroundService(Intent(app, OverlayService::class.java))
            open(Intent().setComponent(ComponentName(instrumentation.context.packageName, PasteTarget::class.java.name)))
            item(By.desc("粘贴目标")).click()
            device.waitForIdle()
            val bubble = item(By.desc("UClip，展开最近记录"))
            val initial = bubble.visibleCenter
            val otherX = if (initial.x > device.displayWidth / 2) 20 else device.displayWidth - 20
            device.drag(initial.x, initial.y, otherX, device.displayHeight / 3, 30)
            val left = otherX < device.displayWidth / 2
            assertTrue(kotlin.math.abs(overlayBounds(left).centerX() - initial.x) > device.displayWidth / 2)
            rotate(true)
            overlayBounds(left)
            rotate(false)
            val restored = overlayBounds(left)
            device.click(restored.centerX(), restored.centerY())
            val panel = overlayBounds(left, expanded = true)
            val firstRowY = panel.top + (74 * app.resources.displayMetrics.density).toInt()
            device.click(panel.centerX(), firstRowY)
            overlayBounds(left)
            item(By.text("粘贴系统剪贴板")).click()
            assertEquals(text, item(By.desc("粘贴目标")).text)
            assertEquals(before, app.history.snapshot())
            open(Intent(app, MainActivity::class.java))
            item(By.text("从剪贴板保存")).click()
            item(By.text("已保存"))
            val after = app.history.snapshot()
            assertEquals(text, after.first().text)
            assertTrue(after.first().savedAt > before.first().savedAt)
            assertEquals(1, after.count { it.text == text })
            device.executeShellCommand("appops set ${app.packageName} SYSTEM_ALERT_WINDOW deny")
            assertTrue(device.wait(Until.gone(By.desc("UClip，展开最近记录")), 10000))
        } finally {
            device.unfreezeRotation()
            device.executeShellCommand("appops set ${app.packageName} SYSTEM_ALERT_WINDOW " + if (permission) "allow" else "default")
            prefs.edit().putBoolean("enabled", wasEnabled).commit()
            if (!wasEnabled) app.stopService(Intent(app, OverlayService::class.java))
        }
    }
}
