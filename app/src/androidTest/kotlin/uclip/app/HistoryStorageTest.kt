package uclip.app

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class HistoryStorageTest {
    @Test fun saveEvictAndReopen() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "history-test-" + UUID.randomUUID()
        fun withDatabase(action: (HistoryDatabase) -> Unit) {
            val database = Room.databaseBuilder(context, HistoryDatabase::class.java, name).build()
            try { action(database) } finally { database.close() }
        }
        try {
            withDatabase { database ->
                val history = History(database)
                for (n in 0..100) history.save("记录 $n")
                val previous = history.snapshot()
                assertEquals(100, previous.size)
                assertFalse(previous.any { it.text == "记录 0" })
                history.save("记录 100", id = previous.first().id)
                assertEquals(previous, history.snapshot())
                assertTrue(runCatching { history.save("字".repeat(MAX_TEXT_BYTES)) }.isFailure)
                assertEquals(previous, history.snapshot())
                history.save("记录 1")
            }
            withDatabase { database ->
                val restored = database.clips().snapshot()
                assertEquals(100, restored.size)
                assertEquals("记录 1", restored.first().text)
                assertEquals(1, restored.count { it.text == "记录 1" })
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
