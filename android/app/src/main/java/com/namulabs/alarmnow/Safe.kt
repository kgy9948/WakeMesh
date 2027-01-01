package com.namulabs.alarmnow

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 밖에서 온 것을 믿기 전에 보는 곳 (Android 에 기대지 않아 단위 시험이 됨).
 * 중계 서버는 내용을 읽거나 지어낼 수 없지만(AES-GCM), 옛 암호문을 다시 보내거나 이상한 글로 앱을 멈추게 해 볼 수는 있다.
 */
object Safe {
    const val MAX_LINE = 64 * 1024L
    const val MAX_TEXT = 512 * 1024

    /** 괄호가 이만큼 넘게 겹친 JSON 은 읽지 않음: org.json 은 겹친 만큼 깊이 들어가다 스택이 넘쳐 앱이 꺼진다 */
    fun shallow(s: String, max: Int = 40): Boolean {
        var d = 0; var str = false; var i = 0
        while (i < s.length) {
            val c = s[i]
            if (str) { if (c == '\\') i++ else if (c == '"') str = false }
            else when (c) { '"' -> str = true; '[', '{' -> if (++d > max) return false; ']', '}' -> d-- }
            i++
        }
        return true
    }
    fun json(s: String): JSONObject { require(shallow(s)) { "JSON" }; return JSONObject(s) }

    /** 보이지 않는 글자를 뺌 (줄바꿈은 둠). 글의 방향을 뒤집는 글자가 섞이면 알림이 다른 말로 보일 수 있음 */
    fun clean(s: String): String = if (s.none(::hidden)) s else s.filterNot(::hidden)
    private fun hidden(c: Char) = (c < ' ' && c != '\n') || c in '\u007f'..'\u009f' || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069' || c == '\u200e' || c == '\u200f' || c == '\u061c' || c == '\ufeff' || c == '\u2028' || c == '\u2029'

    // ── 연결 코드 ──
    private val TOPIC = Regex("[A-Za-z0-9_-]{1,64}")
    fun topicOk(t: String) = TOPIC.matches(t)
    /** 중계 서버 주소: https 만, 물음표 · 우물 정 · 계정 이름이 섞인 것은 안 됨 */
    fun serverOk(s: String, http: Boolean = false): Boolean {
        if (s.length > 200 || s.any { it <= ' ' || it == '?' || it == '#' || it == '@' || it == '\\' }) return false
        val u = runCatching { java.net.URI(s) }.getOrNull() ?: return false
        return (u.scheme == "https" || http && u.scheme == "http") && !u.host.isNullOrEmpty()
    }

    // ── 업데이트 ──
    private val FILES = "https://github.com/kgy9948/WakeMesh/releases/download/"
    /** 이 앱의 GitHub 릴리스에 있는 파일인지 */
    fun ours(url: String?, test: String = ""): Boolean {
        if (url == null || ".." in url || '\\' in url || '?' in url || '#' in url) return false
        val base = if (test.isNotEmpty()) "$test/files/" else FILES
        return url.startsWith(base) && url.removePrefix(base).split('/').let { it.size == 2 && it.all { x -> x.isNotEmpty() } }
    }
    fun digest(s: String?): String? = s?.takeIf { it.startsWith("sha256:") }?.substring(7)?.lowercase()?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    /** 릴리스에서 이 앱의 APK: WakeMesh-<버전>.apk 를 먼저, 없으면 아무 APK */
    fun apk(assets: JSONArray?): JSONObject? {
        val l = (0 until (assets?.length() ?: 0)).mapNotNull { assets!!.optJSONObject(it) }.filter { it.optString("name").endsWith(".apk", true) }
        return l.firstOrNull { it.optString("name").startsWith("WakeMesh-", true) } ?: l.firstOrNull()
    }
    /** 사이트의 releases.json 에서 같은 주소 파일의 확인 값 (같은 주소의 값이라 오래된 목록도 괜찮음) */
    fun siteDigest(site: JSONObject, url: String): String? {
        val l = site.optJSONObject("repos")?.optJSONArray("WakeMesh") ?: return null
        for (i in 0 until l.length()) { val a = l.optJSONObject(i)?.optJSONArray("assets") ?: continue
            for (k in 0 until a.length()) a.optJSONObject(k)?.let { if (it.optString("browser_download_url") == url) digest(it.optString("digest"))?.let { d -> return d } } }
        return null
    }
    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256"); val b = ByteArray(1 shl 16)
        f.inputStream().use { i -> while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

}
