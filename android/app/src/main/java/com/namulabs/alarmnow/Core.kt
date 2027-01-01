package com.namulabs.alarmnow

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        load(this)
        runCatching { Labs.recover(this) }
    }
    companion object {
        /** 켜졌을 때, 그리고 잠금을 처음 풀었을 때 (그때부터 연결 정보를 읽을 수 있음) */
        fun load(ctx: Context) {
            Store.init(ctx); History.init(ctx); PhoneAlarms.init(ctx); Guardian.init(ctx)
            Ringer.channels(ctx); History.channel(ctx); if (Vault.unlocked(ctx)) UpdateCheck.init(ctx)      // 잠금을 풀기 전에는 보통 저장소를 읽을 수 없음 (읽으면 앱이 꺼짐)
            PhoneAlarms.schedule(ctx); Guardian.schedule(ctx)
        }
    }
}

/**
 * PC 와 같은 형식: "an1." + base64url(iv16 | AES-256-CBC 암호문 | HMAC-SHA256 32)
 * 키에서 HMAC 으로 암호 키("enc") · 확인 키("mac")를 나눠 쓴다. 확인이 맞지 않는 메시지는 버린다.
 */
object Crypto {
    private fun derive(key: ByteArray, what: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(what.toByteArray())

    private fun tag(key: ByteArray, body: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(derive(key, "mac"), "HmacSHA256")); update("an1".toByteArray()) }.doFinal(body)

    fun open(msg: String, key: ByteArray): JSONObject? {
        if (!msg.startsWith("an1.")) return null
        val all = runCatching { b64(msg.substring(4)) }.getOrNull() ?: return null
        if (all.size < 16 + 16 + 32) return null
        val body = all.copyOfRange(0, all.size - 32)
        if (!MessageDigest.isEqual(tag(key, body), all.copyOfRange(all.size - 32, all.size))) return null
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(derive(key, "enc"), "AES"), IvParameterSpec(body, 0, 16))
        return runCatching { Safe.json(String(c.doFinal(body, 16, body.size - 16), Charsets.UTF_8)) }.getOrNull()
    }

    fun seal(json: JSONObject, key: ByteArray): String {
        val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derive(key, "enc"), "AES"), IvParameterSpec(iv))
        val body = iv + c.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        return "an1." + Base64.encodeToString(body + tag(key, body), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    fun b64(s: String): ByteArray = Base64.decode(s, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}

/** 연결 정보 · 설정 (SharedPreferences). Compose 화면이 따라오도록 상태 값으로도 둔다 */
object Store {
    private lateinit var p: SharedPreferences
    var server by mutableStateOf(""); private set
    var down by mutableStateOf(""); private set
    var up by mutableStateOf(""); private set
    var pcName by mutableStateOf(""); private set
    /** 화면 테마: system · dark · light */
    var theme by mutableStateOf("system")
    var vibrate by mutableStateOf(true)
    /** 다른 기기(PC · 다른 폰)의 알람을 이 폰에서도 울리기 */
    var ringHere by mutableStateOf(true)
    /** 이 폰 시계 앱의 알람이 울리면 PC · 다른 기기에도 알리기 (알림 접근 필요) */
    var share by mutableStateOf(true)
    var status by mutableStateOf("")
    var connected by mutableStateOf(false)
    /** 마지막으로 받은 알람 (화면에 표시) */
    var last by mutableStateOf("")
    /** 알람 소리 uri ("" = 폰의 기본 알람 소리) */
    var sound by mutableStateOf("")
    /** 점점 커지는 소리 (초, 0 = 끔) */
    var fade by mutableStateOf(0)
    /** 이 폰 알람의 다시 알림 (분) · 최대 울림 (분) */
    var snooze by mutableStateOf(5)
    var ringMax by mutableStateOf(10)
    /** PC 가 알려 준 '이 폰에서 울릴 PC 다음 알람' (초, 0 = 없음) */
    var pcNextAt by mutableStateOf(0L)
    var pcNextLabel by mutableStateOf("")
    var pcNextTime by mutableStateOf("")
    /** 🧪 실험실 (기본 꺼짐) */
    var labShake by mutableStateOf(false)
    var labFlash by mutableStateOf(false)
    var labBright by mutableStateOf(false)
    var labVol by mutableStateOf(false)
    var labDnd by mutableStateOf(false)
    var labWake by mutableStateOf(false)
    var labLight by mutableStateOf(false)
    private lateinit var app: Context

    val paired get() = down.isNotEmpty() && key != null
    val key: ByteArray? get() = p.getString("key", null)?.let { runCatching { Crypto.b64(it) }.getOrNull() }
    var lastId: String?
        get() = p.getString("lastId", null)
        set(v) { p.edit().putString("lastId", v).apply() }
    val pairedAt get() = p.getLong("pairedAt", 0)

    fun init(ctx: Context) {
        app = ctx.applicationContext ?: ctx; p = Vault.settings(ctx); runCatching { Vault.mirror(ctx) }
        server = p.getString("server", "") ?: ""; down = p.getString("down", "") ?: ""; up = p.getString("up", "") ?: ""
        pcName = p.getString("pc", "") ?: ""; theme = p.getString("theme", "system") ?: "system"
        vibrate = p.getBoolean("vibrate", true); last = p.getString("last", "") ?: ""
        ringHere = p.getBoolean("ringHere", true); share = p.getBoolean("share", true)
        sound = p.getString("sound", "") ?: ""; fade = p.getInt("fade", 0); snooze = p.getInt("snoozeMin", 5); ringMax = p.getInt("ringMax", 10)
        pcNextAt = p.getLong("pcNextAt", 0); pcNextLabel = p.getString("pcNextLabel", "") ?: ""; pcNextTime = p.getString("pcNextTime", "") ?: ""
        labShake = p.getBoolean("lab.shake", false); labFlash = p.getBoolean("lab.flash", false); labBright = p.getBoolean("lab.bright", false)
        labVol = p.getBoolean(Labs.VOL, false); labDnd = p.getBoolean(Labs.DND, false); labWake = p.getBoolean(Labs.WAKE, false); labLight = p.getBoolean("lab.light", false)
    }
    private fun SharedPreferences.Editor.keep() { apply(); runCatching { Vault.mirror(app) } }

    fun saveSound(v: String) { sound = v; p.edit().putString("sound", v).keep() }
    fun saveFade(v: Int) { fade = v; p.edit().putInt("fade", v).keep() }
    fun saveSnooze(v: Int) { snooze = v; p.edit().putInt("snoozeMin", v).keep() }
    fun savePcNext(at: Long, label: String, time: String) {
        pcNextAt = at; pcNextLabel = label; pcNextTime = time
        p.edit().putLong("pcNextAt", at).putString("pcNextLabel", label).putString("pcNextTime", time).apply()
    }
    fun saveLab(key: String, v: Boolean) {
        when (key) { "lab.shake" -> labShake = v; "lab.flash" -> labFlash = v; "lab.bright" -> labBright = v; "lab.light" -> labLight = v
            Labs.VOL -> labVol = v; Labs.DND -> labDnd = v; Labs.WAKE -> labWake = v }
        p.edit().putBoolean(key, v).keep()
    }

    /** 처음 설정 마법사를 보여 줄지 (화면 상태) */
    var showSetup by mutableStateOf(false)
    /** 앱 시작: 새로 설치했으면 마법사를 띄우고, 이전 버전에서 업데이트했으면 본 것으로 (업데이트 뒤 다시 뜨지 않게) */
    fun checkSetup(ctx: Context) {
        if (p.contains("setup.done")) { if (!p.getBoolean("setup.done", false)) showSetup = true; return }
        val updated = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).let { it.lastUpdateTime > it.firstInstallTime + 1000 } }.getOrDefault(false)
        val old = updated || paired || p.contains("theme")
        p.edit().putBoolean("setup.done", old).apply()
        if (!old) showSetup = true
    }
    /** 마법사를 열었음 (중간에 닫아도 본 것으로) */
    fun setupSeen() { p.edit().putBoolean("setup.done", true).apply() }

    fun saveTheme(t: String) { theme = t; p.edit().putString("theme", t).keep() }
    fun saveVibrate(v: Boolean) { vibrate = v; p.edit().putBoolean("vibrate", v).keep() }
    fun saveRingHere(v: Boolean) { ringHere = v; p.edit().putBoolean("ringHere", v).keep() }
    fun saveShare(v: Boolean) { share = v; p.edit().putBoolean("share", v).apply() }
    fun saveLast(s: String) { last = s; p.edit().putString("last", s).apply() }

    fun s(id: Int, vararg a: Any?): String = app.getString(id, *a)
    /** 코드가 이어 줄 PC 이름과 중계 서버 (읽을 수 없는 코드면 null): 연결하기 전에 물어볼 때 보여 줌 */
    fun peek(code: String): Pair<String, String>? { val u = runCatching { Uri.parse(code.trim()) }.getOrNull() ?: return null; if (u.scheme != "alarmnow" || u.host != "pair") return null
        return Safe.clean(u.getQueryParameter("n") ?: "PC").take(60) to (runCatching { Uri.parse(u.getQueryParameter("s") ?: "").host }.getOrNull() ?: "?") }

    /** 페어링 코드: alarmnow://pair?v=1&s=<서버>&k=<키>&d=<PC→폰 토픽>&u=<폰→PC 토픽>&i=<자리 id>&n=<PC 이름> */
    fun pair(code: String): String? {
        val u = runCatching { Uri.parse(code.trim()) }.getOrNull() ?: return tr("코드를 읽지 못했습니다", "Could not read the code")
        if (u.scheme != "alarmnow" || u.host != "pair") return tr("WakeMesh 연결 코드가 아닙니다", "This is not a WakeMesh link code")
        val s = u.getQueryParameter("s") ?: return tr("연결 코드가 온전하지 않습니다", "The link code is incomplete")
        val k = u.getQueryParameter("k") ?: return tr("연결 코드가 온전하지 않습니다", "The link code is incomplete")
        val d = u.getQueryParameter("d") ?: return tr("연결 코드가 온전하지 않습니다", "The link code is incomplete")
        val up = u.getQueryParameter("u") ?: return tr("연결 코드가 온전하지 않습니다", "The link code is incomplete")
        if (runCatching { Crypto.b64(k) }.getOrNull()?.size != 32) return tr("연결 코드가 온전하지 않습니다", "The link code is incomplete")
        if (!Safe.serverOk(s, http = BuildConfig.TEST_BASE.isNotEmpty()) || !Safe.topicOk(d) || !Safe.topicOk(up)) return tr("연결 코드의 주소가 올바르지 않습니다", "The address in the link code is not valid")
        val name = Safe.clean(u.getQueryParameter("n") ?: "PC").take(60)
        p.edit().putString("server", s.trimEnd('/')).putString("down", d).putString("up", up).putString("key", k).putString("pc", name)
            .putLong("pairedAt", System.currentTimeMillis() / 1000).remove("lastId").commit()
        server = s.trimEnd('/'); down = d; this.up = up; pcName = name
        return null
    }

    fun unpair() {
        p.edit().remove("server").remove("down").remove("up").remove("key").remove("pc").remove("lastId").remove("pcNextAt").apply()
        server = ""; down = ""; up = ""; pcName = ""; pcNextAt = 0
    }
}

/** 폰 → PC (끄기 · 다시 알림 · 연결 알림). 실패해도 다른 기기 · PC 의 알람은 각자 시간이 되면 멈춘다 */
object Relay {
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val deviceName: String get() = (Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL).trim()

    /** sure = 갈 때까지 다시 보냄 (2초 · 4 · 8 … 2분까지): 울림 · 끔이 잠깐의 끊김으로 사라지지 않게 */
    fun send(msg: JSONObject, sure: Boolean = true) {
        val key = Store.key ?: return
        val url = "${Store.server}/${Store.up}"
        if (Store.up.isEmpty()) return
        msg.put("ts", System.currentTimeMillis() / 1000)
        val body = Crypto.seal(msg, key)
        scope.launch {
            val until = android.os.SystemClock.elapsedRealtime() + 120_000; var wait = 2000L
            while (true) {
                val ok = runCatching { http.newCall(Request.Builder().url(url).post(body.toRequestBody("text/plain".toMediaType())).build()).execute().use { it.isSuccessful } }.getOrDefault(false)
                if (ok || !sure || android.os.SystemClock.elapsedRealtime() > until) return@launch
                kotlinx.coroutines.delay(wait); wait = (wait * 2).coerceAtMost(20_000)
            }
        }
    }
}
