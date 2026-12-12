package uclip.app

import android.net.Uri
import android.content.Intent
import androidx.test.uiautomator.*
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SyncTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as UClipApp

    private fun seed(from: Int): List<Clip> = (from until from + 70).map {
        Clip(UUID.nameUUIDFromBytes("$from/$it".toByteArray()).toString(), "正文 $it\n第 2 行", 100L + it, false)
    }

    @Test fun exchange() {
        val db = Room.inMemoryDatabaseBuilder(app, HistoryDatabase::class.java).build()
        val role = InstrumentationRegistry.getArguments().getString("peerRole")
        val history = if (role == null) History(db) else app.history
        val sync = if (role == null) RecentSync(app, history) else app.sync
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        fun tap(label: String) {
            val objectOnScreen = device.wait(Until.findObject(By.text(label)), 8000)
            requireNotNull(objectOnScreen) { "找不到 $label" }.click()
        }
        if (role != null) {
            device.wakeUp()
            device.executeShellCommand("wm dismiss-keyguard")
            app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            tap("设置")
        }
        val file = File(app.filesDir, "sync-test-invite")
        try {
            val a = seed(0)
            val b = seed(50)
            val expected = recent(a + b)
            history.merge(if (role == "client") b else a)
            if (role == "client") {
                val address = file.readText().trim()
                instrumentation.runOnMainSync { app.copyText(address, true) }
                tap("粘贴邀请")
                tap("立即同步")
                assertTrue(device.wait(Until.hasObject(By.textStartsWith("已同步 ·")), 20000))
                tap("立即同步")
                assertTrue(device.wait(Until.hasObject(By.text("已同步 · 发送 0 条，接收 0 条")), 20000))
                assertEquals("已同步 · 发送 0 条，接收 0 条", sync.status.value)
            } else {
                if (role == "host") {
                    tap("开始接收")
                    assertTrue(device.wait(Until.hasObject(By.text("复制邀请")), 10000))
                    tap("复制邀请")
                } else sync.startHosting()
                val address = sync.invitation.value
                if (role == "host") {
                    file.writeText(address)
                    val end = System.currentTimeMillis() + 90000
                    while (sync.status.value != "已同步 · 发送 0 条，接收 0 条" && System.currentTimeMillis() < end) {
                        Thread.sleep(100)
                    }
                } else {
                    val otherDb = Room.inMemoryDatabaseBuilder(app, HistoryDatabase::class.java).build()
                    try {
                        val other = History(otherDb)
                        other.merge(b)
                        val client = RecentSync(app, other)
                        val local = Uri.parse(address).buildUpon().encodedAuthority("127.0.0.1:${Uri.parse(address).port}").build().toString()
                        val invalid = local.substringBeforeLast('.') + "." + "0".repeat(32)
                        assertTrue(runCatching { client.connect(invalid) }.isFailure)
                        assertEquals(recent(b), other.snapshot())
                        client.connect(local)
                        assertEquals(expected, other.snapshot())
                        client.connect(local)
                        assertEquals("已同步 · 发送 0 条，接收 0 条", client.status.value)
                    } finally { otherDb.close() }
                }
            }
            assertEquals(expected, history.snapshot())
        } finally {
            sync.stopHosting()
            db.close()
            if (role != null) file.delete()
        }
    }
}
