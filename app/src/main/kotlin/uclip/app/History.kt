package uclip.app

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import java.security.MessageDigest
import java.util.UUID

const val HISTORY_LIMIT = 100
const val MAX_TEXT_BYTES = 64 * 1024
const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

@Entity(tableName = "clips")
data class Clip(@PrimaryKey val id: String, val text: String, val savedAt: Long, val sensitive: Boolean)

internal fun recent(clips: List<Clip>): List<Clip> = clips
    .sortedWith(compareByDescending<Clip> { it.savedAt }.thenBy { it.id })
    .distinctBy { it.text }
    .take(HISTORY_LIMIT)

@Dao
interface HistoryDao {
    @Query("SELECT * FROM clips ORDER BY savedAt DESC, id")
    fun observe(): Flow<List<Clip>>

    @Query("SELECT * FROM clips ORDER BY savedAt DESC, id")
    fun snapshot(): List<Clip>

    @Query("SELECT * FROM clips WHERE id = :id")
    fun find(id: String): Clip?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun write(clips: List<Clip>)

    @Query("DELETE FROM clips WHERE id NOT IN (:ids)")
    fun trim(ids: List<String>)
}

@Database(entities = [Clip::class], version = 1, exportSchema = false)
abstract class HistoryDatabase : RoomDatabase() {
    abstract fun clips(): HistoryDao
}

class History(private val db: HistoryDatabase) {
    private val dao = db.clips()
    val changes = dao.observe()
    fun snapshot() = dao.snapshot()
    fun find(id: String) = dao.find(id)

    fun save(text: String, sensitive: Boolean = false, id: String = UUID.randomUUID().toString()) {
        require(text.isNotEmpty()) { "没有可保存的文字" }
        require(text.toByteArray().size <= MAX_TEXT_BYTES) { "单条文字最多可保存 64 KiB" }
        db.runInTransaction {
            if (dao.find(id) == null) {
                val old = dao.snapshot()
                val time = maxOf(System.currentTimeMillis(), (old.maxOfOrNull { it.savedAt } ?: 0) + 1)
                applyWindow(old, listOf(Clip(id, text, time, sensitive)))
            }
        }
    }

    fun merge(incoming: List<Clip>) = db.runInTransaction {
        applyWindow(dao.snapshot(), incoming)
    }

    private fun applyWindow(old: List<Clip>, incoming: List<Clip>) {
        val next = recent(old + incoming)
        val existing = old.associateBy { it.id }
        val changed = next.filter { it != existing[it.id] }
        if (changed.isNotEmpty()) dao.write(changed)
        if (old.any { row -> next.none { it.id == row.id } }) dao.trim(next.map { it.id })
    }
}

fun digest(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

open class UClipApp : Application() {
    open val history: History by lazy {
        History(Room.databaseBuilder(this, HistoryDatabase::class.java, "history.db").build())
    }
    val sync by lazy { RecentSync(this, history) }
}

fun Context.copyText(text: String, sensitive: Boolean = false) {
    val data = ClipData.newPlainText("UClip", text)
    if (sensitive) data.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE, true) }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(data)
}
