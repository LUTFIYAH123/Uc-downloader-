package com.aripin.ucdownloader

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = if (intent?.action == Intent.ACTION_SEND)
            intent.getStringExtra(Intent.EXTRA_TEXT) ?: "" else ""
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFFE86F00))) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.safeDrawingPadding()) { App(shared) }
                }
            }
        }
    }
}

@Composable
fun App(initial: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var login by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf(initial) }
    var pass by remember { mutableStateOf("") }
    var share by remember { mutableStateOf<Share?>(null) }
    var path by remember { mutableStateOf(listOf<Pair<String, String>>()) }
    var files by remember { mutableStateOf(listOf<UcFile>()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    if (login) {
        LoginScreen { login = false }
        return
    }

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = "❌ ${e.message ?: e.javaClass.simpleName}" }
            finally { busy = false }
        }
    }

    fun open(s: Share, newPath: List<Pair<String, String>>) = run {
        status = "Memuat daftar file..."
        files = s.list(newPath.lastOrNull()?.first ?: "0")
        share = s
        path = newPath
        status = "${files.size} item"
    }

    fun download(list: List<UcFile>) = run {
        val s = share ?: return@run
        if (Session.cookie().isEmpty()) error("Login dulu, baru bisa mengunduh")
        var ok = 0
        val failed = mutableListOf<String>()
        list.forEachIndexed { i, f ->
            status = "Menyiapkan ${i + 1}/${list.size}: ${f.name}"
            try {
                enqueue(ctx, s.downloadUrl(f), f.name)
                ok++
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed += "${f.name} — ${e.message}" }
        }
        status = "✅ $ok file masuk antrean unduhan (folder Download/UCDrive)" +
            if (failed.isEmpty()) "" else "\n❌ Gagal:\n" + failed.joinToString("\n")
    }

    BackHandler(enabled = path.isNotEmpty() && !busy) {
        share?.let { open(it, path.dropLast(1)) }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("UC Downloader", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { login = true }) { Text("Login") }
            TextButton(onClick = { Session.logout(); status = "Sudah logout" }) { Text("Logout") }
        }
        OutlinedTextField(link, { link = it }, label = { Text("Link share UC Drive") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(pass, { pass = it }, label = { Text("Kode akses (kalau ada)") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
            val id = parseShareId(link)
            if (id == null) status = "❌ Link tidak dikenali. Contoh: $WEB/s/abc123def"
            else open(Share(id, pass.trim()), emptyList())
        }) { Text("Buka link") }

        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        if (status.isNotEmpty()) Text(status, fontSize = 13.sp, maxLines = 8,
            modifier = Modifier.padding(vertical = 8.dp))

        if (path.isNotEmpty()) {
            TextButton(enabled = !busy, onClick = { share?.let { open(it, path.dropLast(1)) } }) {
                Text("← /" + path.joinToString("/") { it.second })
            }
        }
        val onlyFiles = files.filter { !it.dir }
        if (onlyFiles.size > 1) {
            OutlinedButton(enabled = !busy, onClick = { download(onlyFiles) }) {
                Text("Unduh semua file di sini (${onlyFiles.size})")
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            items(files, key = { it.fid }) { f ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = f.dir && !busy) { share?.let { open(it, path + (f.fid to f.name)) } }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (f.dir) "📁" else "📄", fontSize = 22.sp)
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(f.name, maxLines = 2)
                        Text(if (f.dir) "Folder" else human(f.size), fontSize = 12.sp, color = Color.Gray)
                    }
                    if (!f.dir) TextButton(enabled = !busy, onClick = { download(listOf(f)) }) { Text("Unduh") }
                }
                HorizontalDivider()
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(done: () -> Unit) {
    BackHandler { done() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Login di bawah, lalu tekan Selesai", fontSize = 13.sp, modifier = Modifier.weight(1f))
            Button(onClick = { CookieManager.getInstance().flush(); done() }) { Text("Selesai") }
        }
        AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(), factory = { c ->
            WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = settings.userAgentString.replace("; wv", "")
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webViewClient = WebViewClient()
                loadUrl(WEB)
            }
        }, onRelease = { it.destroy() })
    }
}

fun enqueue(ctx: Context, url: String, name: String) {
    val safe = name.replace(Regex("[\\\\/:*?\"<>|]+"), "_").trim().trim('.').ifEmpty { "file" }
    val req = DownloadManager.Request(Uri.parse(url))
        .setTitle(safe)
        .addRequestHeader("User-Agent", UA)
        .addRequestHeader("Referer", "$WEB/")
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "UCDrive/$safe")
    (ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
    Toast.makeText(ctx, "Mengunduh $safe", Toast.LENGTH_SHORT).show()
}

fun human(b: Long): String = when {
    b >= 1L shl 30 -> "%.2f GB".format(b / 1073741824.0)
    b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
    else -> "%.0f KB".format(b / 1024.0)
}
