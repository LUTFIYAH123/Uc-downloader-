package com.aripin.ucdownloader

import android.net.Uri
import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UcFile(val fid: String, val name: String, val size: Long, val dir: Boolean, val token: String)

const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
const val WEB = "https://drive.ucweb.com"
private const val API = "https://m-intldrive.ucweb.com/1/clouddrive"
private const val Q = "ve=&fve=1.8.8&pr=UCBrowser&fr=pc&cc=&sys=darwin&ut=&ch=&pc="

object Session {
    fun cookie(): String {
        val cm = CookieManager.getInstance()
        val map = LinkedHashMap<String, String>()
        for (u in listOf("https://m-intldrive.ucweb.com", WEB, "https://ucweb.com")) {
            cm.getCookie(u)?.split(";")?.forEach {
                val i = it.indexOf('=')
                if (i > 0) map.putIfAbsent(it.substring(0, i).trim(), it.substring(i + 1).trim())
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun logout() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
}

class Share(val pwdId: String, val passcode: String) {
    private var stoken = ""

    private suspend fun call(path: String, body: JSONObject?, extra: String = ""): JSONObject =
        withContext(Dispatchers.IO) {
            val c = URL("$API$path?$Q$extra").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 20000
                c.readTimeout = 30000
                c.setRequestProperty("User-Agent", UA)
                c.setRequestProperty("Origin", WEB)
                c.setRequestProperty("Referer", "$WEB/")
                c.setRequestProperty("X-U-Req-Res-Encoding", "no")
                val ck = Session.cookie()
                if (ck.isNotEmpty()) c.setRequestProperty("Cookie", ck)
                if (body != null) {
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toString().toByteArray()) }
                }
                val code = c.responseCode
                val stream = if (code < 400) c.inputStream else c.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                val json = try { JSONObject(text) } catch (e: Exception) {
                    error("Respons server tidak dikenali (HTTP $code): ${text.take(160)}")
                }
                if (json.optInt("status") != 200) {
                    error("UC menolak (${json.opt("code")}): ${json.optString("message", "tanpa pesan")}")
                }
                json
            } finally {
                c.disconnect()
            }
        }

    suspend fun list(parent: String): List<UcFile> {
        val out = mutableListOf<UcFile>()
        var page = 1
        while (true) {
            val body = JSONObject()
                .put("pwd_id", pwdId).put("passcode", passcode).put("pdir_fid", parent)
                .put("force", 0).put("page", page).put("size", 100)
                .put("fetch_banner", 1).put("fetch_share", 1).put("fetch_total", 1)
                .put("sort", "").put("banner_platform", "others").put("web_platform", "pc")
                .put("fetch_error_background", 1).put("fetch_follow_status", 1).put("ip_limit", "")
            if (stoken.isNotEmpty()) body.put("stoken", stoken)
            val root = call("/share/sharepage/v2/detail", body)
            val data = root.getJSONObject("data")
            data.optJSONObject("token_info")?.optString("stoken")
                ?.takeIf { it.isNotEmpty() }?.let { stoken = it }
            val arr = data.optJSONObject("detail_info")?.optJSONArray("list") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                out += UcFile(f.getString("fid"), f.optString("file_name", "file"),
                    f.optLong("size"), f.optBoolean("dir"), f.optString("share_fid_token"))
            }
            val meta = data.optJSONObject("metadata") ?: root.optJSONObject("metadata")
            val total = meta?.optJSONObject("detail_meta")?.optInt("_total") ?: 0
            if (arr.length() == 0 || out.size >= total) break
            page++
        }
        return out
    }

    /** Simpan file share ke drive pengguna, lalu minta link unduhan bertanda tangan. */
    suspend fun downloadUrl(f: UcFile): String {
        val body = JSONObject()
            .put("pwd_id", pwdId).put("stoken", stoken)
            .put("fid_list", JSONArray().put(f.fid))
            .put("fid_token_list", JSONArray().put(f.token))
            .put("to_pdir_fid", "0").put("pdir_fid", "0").put("scene", "link")
        val task = call("/share/sharepage/save", body).getJSONObject("data").getString("task_id")
        var saved = ""
        for (i in 0 until 60) {
            val d = call("/task", null, "&task_id=${Uri.encode(task)}&retry_index=$i").getJSONObject("data")
            when (d.optInt("status")) {
                2 -> {
                    saved = d.optJSONObject("save_as")?.optJSONArray("save_as_top_fids")?.optString(0) ?: ""
                    if (saved.isEmpty()) error("File tersimpan tapi ID-nya tidak diterima")
                }
                3 -> error("Gagal menyimpan ke drive (cek sisa kapasitas akunmu)")
            }
            if (saved.isNotEmpty()) break
            delay(1000)
        }
        if (saved.isEmpty()) error("Waktu habis saat menyimpan ke drive")
        val res = call("/file/download", JSONObject().put("fids", JSONArray().put(saved)))
        val url = res.optJSONArray("data")?.optJSONObject(0)?.optString("download_url") ?: ""
        if (url.isEmpty()) error("UC tidak memberikan link unduhan")
        return url
    }
}

fun parseShareId(text: String): String? =
    (Regex("/(?:s|share)/([0-9a-zA-Z]{8,})").find(text)
        ?: Regex("pwd_id=([0-9a-zA-Z]{8,})").find(text))?.groupValues?.get(1)
