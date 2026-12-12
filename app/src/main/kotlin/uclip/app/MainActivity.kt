package uclip.app

import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
fun UClipTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) darkColors(
        primary = Color(0xffb5cda3), background = Color(0xff151817), surface = Color(0xff191d1a),
        onSurface = Color(0xffedf0e9), onBackground = Color(0xffedf0e9)
    ) else lightColors(
        primary = Color(0xff45623b), background = Color(0xfff4f5ef), surface = Color(0xfffcfcf8),
        onSurface = Color(0xff293025), onBackground = Color(0xff293025)
    )
    MaterialTheme(colors = colors) {
        Surface(modifier = Modifier.fillMaxSize().safeDrawingPadding(), color = colors.background, content = content)
    }
}

private fun formattedTime(at: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))

class MainActivity : ComponentActivity() {
    private val app get() = application as UClipApp
    private val overlayIntent by lazy { Intent(this, OverlayService::class.java) }
    private val prefs by lazy { getSharedPreferences("overlay", MODE_PRIVATE) }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(this)) enableOverlay(userInitiated = true) else notice("未授予悬浮权限，仍可在历史中复制")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { UClipTheme { Home() } }
    }

    override fun onResume() {
        super.onResume()
        if (prefs.getBoolean("enabled", false)) {
            if (Settings.canDrawOverlays(this)) enableOverlay() else disableOverlay()
        }
    }

    private fun enableOverlay(userInitiated: Boolean = false) {
        prefs.edit().putBoolean("enabled", true).apply()
        startForegroundService(overlayIntent)
        if (userInitiated && android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("notificationRequested", false)) {
            prefs.edit().putBoolean("notificationRequested", true).apply()
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun disableOverlay() {
        prefs.edit().putBoolean("enabled", false).apply()
        stopService(overlayIntent)
    }

    private fun notice(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    @Composable
    private fun Home() {
        var page by rememberSaveable { mutableStateOf("history") }
        val rows by app.history.changes.collectAsState(emptyList())
        val overlay by OverlayService.running.collectAsState()
        val scope = rememberCoroutineScope()
        val scaffold = rememberScaffoldState()
        var query by rememberSaveable { mutableStateOf("") }
        var detail by rememberSaveable { mutableStateOf<String?>(null) }
        var confirmSensitive by remember { mutableStateOf<String?>(null) }
        var saving by remember { mutableStateOf(false) }
        fun message(text: String) { scope.launch { scaffold.snackbarHostState.currentSnackbarData?.dismiss()
            scaffold.snackbarHostState.showSnackbar(text) } }
        fun save(text: String, sensitive: Boolean) {
            if (saving) return
            saving = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { app.history.save(text, sensitive) }
                    message("已保存")
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { message(e.localizedMessage ?: "保存失败，请重试") }
                finally { saving = false }
            }
        }
        fun copy(clip: Clip) {
            try {
                copyText(clip.text, clip.sensitive)
                if (android.os.Build.VERSION.SDK_INT < 33) message("已复制")
            } catch (_: RuntimeException) { message("复制失败，请重试") }
        }
        BackHandler(page != "history" || detail != null) {
            if (detail != null) detail = null else page = "history"
        }

        Scaffold(scaffoldState = scaffold, backgroundColor = MaterialTheme.colors.background) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
                    Image(painterResource(R.drawable.ic_uclip), null, Modifier.size(30.dp))
                    Text("UClip", Modifier.weight(1f).padding(start = 10.dp), fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                    if (page == "history") TextButton(onClick = { page = "settings" }) { Text("设置") }
                    else TextButton(onClick = { page = "history" }) { Text("返回历史") }
                }
                if (page == "history") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("剪贴历史", Modifier.weight(1f), fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text("${rows.size} / $HISTORY_LIMIT", color = MaterialTheme.colors.primary)
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text("搜索历史") }, trailingIcon = if (query.isEmpty()) null else {
                            { TextButton(onClick = { query = "" }) { Text("清除") } }
                        })
                    val visible = rows.filter { it.text.contains(query, ignoreCase = true) }
                    if (visible.isEmpty()) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Text(if (query.isEmpty()) "从其他应用分享一段文字到 UClip" else "没有匹配的记录")
                        }
                    } else LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        items(visible, key = { it.id }) { clip ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).clickable { detail = clip.id }.padding(vertical = 12.dp)) {
                                    Text(if (clip.sensitive) "敏感内容" else clip.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(formattedTime(clip.savedAt), fontSize = 12.sp, color = MaterialTheme.colors.primary)
                                }
                                TextButton(onClick = { copy(clip) }) { Text("复制") }
                            }
                            Divider()
                        }
                    }
                    Button(onClick = {
                        try {
                            val clip = if (hasWindowFocus()) getSystemService(ClipboardManager::class.java).primaryClip else null
                            val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
                            if (text.isNullOrEmpty()) message("剪贴板中没有可保存的文字")
                            else if (clip?.description?.extras?.getBoolean(SENSITIVE) == true) confirmSensitive = text
                            else save(text, false)
                        } catch (_: RuntimeException) { message("无法读取剪贴板，请从分享菜单保存") }
                    }, enabled = !saving, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp).heightIn(min = 48.dp)) {
                        Text("从剪贴板保存")
                    }
                } else {
                    SettingsContent(overlay, app.sync, onToggle = {
                        if (overlay) disableOverlay()
                        else if (Settings.canDrawOverlays(this@MainActivity)) enableOverlay(userInitiated = true)
                        else permission.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")))
                    }, onPasteInvite = {
                        val clipboard = getSystemService(ClipboardManager::class.java).primaryClip
                        if (clipboard != null && clipboard.itemCount > 0) clipboard.getItemAt(0).text?.toString()
                        else null
                    }, onCopyInvite = {
                        copyText(it, true)
                        if (android.os.Build.VERSION.SDK_INT < 33) notice("已复制设备邀请")
                    })
                }
            }
        }
        rows.firstOrNull { it.id == detail }?.let { selected ->
            AlertDialog(onDismissRequest = { detail = null }, title = { Text("全文") },
                text = { LazyColumn { item { SelectionContainer { Text(selected.text) } } } },
                confirmButton = { TextButton(onClick = { copy(selected); detail = null }) { Text("复制全文") } },
                dismissButton = { TextButton(onClick = { detail = null }) { Text("关闭") } })
        }
        confirmSensitive?.let { text ->
            AlertDialog(onDismissRequest = { confirmSensitive = null }, title = { Text("保存敏感文字？") },
                text = { Text("确认后会加入手机历史，也会参与设备同步。") },
                confirmButton = { TextButton(onClick = { confirmSensitive = null; save(text, true) }) { Text("保存") } },
                dismissButton = { TextButton(onClick = { confirmSensitive = null }) { Text("取消") } })
        }
    }
}

@Composable
private fun SettingsContent(
    overlay: Boolean,
    sync: RecentSync,
    onToggle: () -> Unit,
    onPasteInvite: () -> String?,
    onCopyInvite: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val invite by sync.invitation.collectAsState()
    val status by sync.status.collectAsState()
    val last by sync.lastSuccess.collectAsState()
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    DisposableEffect(sync) { onDispose { sync.stopHosting() } }
    fun work(action: () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { withContext(Dispatchers.IO) { action() } }
            catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { error = e.message ?: "请检查邀请后重试" }
            catch (_: javax.net.ssl.SSLHandshakeException) { error = "设备身份校验失败，请重新复制邀请" }
            catch (_: java.net.UnknownHostException) { error = "找不到邀请中的设备地址" }
            catch (_: java.net.ConnectException) { error = "接收端未开启或网络不通，请重新开启接收" }
            catch (_: java.io.EOFException) { error = "对端已断开连接，请检查邀请后重试" }
            catch (_: java.net.SocketTimeoutException) { error = "连接超时，请确认两台手机在同一局域网" }
            catch (_: Exception) { error = "未能连接，请检查邀请及局域网后重试" }
            finally { busy = false }
        }
    }
    LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("设置", fontSize = 26.sp, fontWeight = FontWeight.Bold) }
        item {
            Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("悬浮图标", fontWeight = FontWeight.SemiBold)
                    Text("在其他应用中点选历史并复制", fontSize = 14.sp)
                }
                Switch(checked = overlay, onCheckedChange = null)
            }
            Divider()
        }
        item { Text("设备同步", fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            Text("两台手机连接同一局域网，合并最近 100 条文字。", fontSize = 14.sp) }
        item {
            Text("在这台手机上接收", fontWeight = FontWeight.SemiBold)
            Text("复制邀请给另一台设备。接收窗口有效期为 10 分钟。", fontSize = 14.sp)
            Row {
                OutlinedButton(onClick = { if (invite.isBlank()) work { sync.startHosting() } else sync.stopHosting() }, enabled = !busy) {
                    Text(if (invite.isBlank()) "开始接收" else "停止接收")
                }
                if (invite.isNotBlank()) TextButton(onClick = { onCopyInvite(invite) }) { Text("复制邀请") }
            }
        }
        item {
            Text("连接另一台手机", fontWeight = FontWeight.SemiBold)
            OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth(), label = { Text("设备邀请") },
                singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { val raw = input; work { sync.connect(raw) } }, enabled = !busy) {
                    Text(if (busy) "正在连接…" else "立即同步")
                }
                TextButton(onClick = {
                    val pasted = runCatching(onPasteInvite).getOrNull()?.trim()
                    if (pasted?.startsWith("uclip://") == true) {
                        input = pasted
                        error = ""
                    } else error = "剪贴板中没有设备邀请"
                }, enabled = !busy) { Text("粘贴邀请") }
            }
        }
        item { if (error.isNotEmpty()) Text(error, color = MaterialTheme.colors.error)
            else if (status.isNotBlank()) Text(status)
            if (last > 0) Text("上次成功 · ${formattedTime(last)}", fontSize = 12.sp)
            Spacer(Modifier.height(16.dp)) }
    }
}
