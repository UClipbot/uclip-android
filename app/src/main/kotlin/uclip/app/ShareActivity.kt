package uclip.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class ShareActivity : ComponentActivity() {
    private lateinit var requestId: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestId = savedInstanceState?.getString("request") ?: UUID.randomUUID().toString()
        val sent = if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain")
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty() else ""
        val valid = sent.isNotEmpty() && sent.toByteArray().size <= MAX_TEXT_BYTES
        val sensitive = intent.clipData?.description?.extras?.getBoolean(SENSITIVE) == true
        setContent {
            UClipTheme {
                var busy by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf("") }
                val scope = rememberCoroutineScope()
                LaunchedEffect(requestId) {
                    val stored = withContext(Dispatchers.IO) {
                        (application as UClipApp).history.find(requestId)
                    }
                    if (stored != null) finish()
                }
                Column(Modifier.fillMaxSize().padding(24.dp)) {
                    Text("保存到 UClip", fontSize = 24.sp)
                    Spacer(Modifier.height(16.dp))
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        Text(when {
                            sent.isEmpty() -> "分享内容中没有文字"
                            !valid -> "单条文字最多可保存 64 KiB"
                            sensitive -> "此内容标记为敏感，保存后会参与同步。"
                            else -> sent
                        })
                    }
                    if (error.isNotBlank()) Text(error, color = MaterialTheme.colors.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { finish() }, enabled = !busy) { Text("取消") }
                        Button(onClick = {
                            busy = true
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        (application as UClipApp).history.save(sent, sensitive, requestId)
                                    }
                                    finish()
                                } catch (_: Exception) { error = "保存失败，请重试"; busy = false }
                            }
                        }, enabled = valid && !busy) { Text("保存") }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("request", requestId)
        super.onSaveInstanceState(outState)
    }
}
