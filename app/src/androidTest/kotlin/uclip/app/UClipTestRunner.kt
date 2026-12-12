package uclip.app

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.runner.AndroidJUnitRunner

// UI exercises may fill the window. Keep the installed user's on-disk history intact.
class UClipTestApp : UClipApp() {
    override val history: History by lazy {
        History(Room.inMemoryDatabaseBuilder(this, HistoryDatabase::class.java).build())
    }
}

class UClipTestRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application =
        super.newApplication(cl, UClipTestApp::class.java.name, context)
}
