package com.namulabs.alarmnow

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject

/** 화면 글: 한국어 · 영어 */
fun tr(ko: String, en: String) = if (java.util.Locale.getDefault().language == "ko") ko else en

/**
 * 다시 켠 뒤 잠금을 아직 풀지 않은 폰(밤사이 시스템 업데이트 등)에서도 읽을 수 있는 저장소.
 * 알람 시각 · 이름과 울리는 데 필요한 설정만 둔다. PC 와의 비밀 키는 여기 두지 않음 (잠금을 푼 뒤에만 읽힘).
 */
object Vault {
    fun unlocked(ctx: Context) = ctx.getSystemService(UserManager::class.java)?.isUserUnlocked != false
    fun open(ctx: Context): SharedPreferences = (if (ctx.isDeviceProtectedStorage) ctx else ctx.createDeviceProtectedStorageContext()).getSharedPreferences("alarms", Context.MODE_PRIVATE)
    /** 보통 설정. 잠금을 풀기 전에는 울리는 데 필요한 것만 든 사본 */
    fun settings(ctx: Context): SharedPreferences = if (unlocked(ctx)) ctx.getSharedPreferences("alarmnow", Context.MODE_PRIVATE)
        else ctx.createDeviceProtectedStorageContext().getSharedPreferences("settings", Context.MODE_PRIVATE)
    /** 울리는 데 필요한 설정을 사본으로 (바꿀 때마다) */
    fun mirror(ctx: Context) {
        if (!unlocked(ctx)) return
        val a = settings(ctx).all; val e = ctx.createDeviceProtectedStorageContext().getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear()
        for (k in listOf("theme", "vibrate", "ringHere", "sound", "fade", "snoozeMin", "ringMax", "lab.shake", "lab.flash", "lab.bright", "lab.light")) when (val v = a[k]) { is String -> e.putString(k, v); is Boolean -> e.putBoolean(k, v); is Int -> e.putInt(k, v) }
        e.apply()
    }
}

/** 울림 기록 (이 폰에만, 최근 100개) + 놓친 알람 알림 */
object History {
    const val CH = "missed"; private const val NOTE = 21
    data class Item(val at: Long, val what: String, val time: String, val label: String, val secs: Int = 0)
    var list by mutableStateOf<List<Item>>(emptyList()); private set
    private lateinit var p: SharedPreferences

    fun init(ctx: Context) {
        p = Vault.open(ctx)
        list = runCatching { JSONArray(p.getString("log", "[]")).let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { Item(it.optLong("at"), it.optString("what"), it.optString("time"), it.optString("label"), it.optInt("s")) } } } }.getOrDefault(emptyList())
    }
    fun add(what: String, time: String, label: String, secs: Int = 0, at: Long = System.currentTimeMillis()) {
        list = (list + Item(at, what, time, label, secs)).takeLast(100); save()
    }
    fun clear() { list = emptyList(); save() }
    private fun save() { p.edit().putString("log", JSONArray().apply { list.forEach { put(JSONObject().put("at", it.at).put("what", it.what).put("time", it.time).put("label", it.label).put("s", it.secs)) } }.toString()).apply() }
    fun name(what: String) = when (what) { "off" -> tr("껐음", "Turned off"); "snooze" -> tr("다시 알림", "Snoozed"); "missed" -> tr("울리지 못함", "Did not ring"); "silent" -> tr("아무도 끄지 않음", "Nobody turned it off"); "guard" -> tr("PC 대신 울림", "Rang for the PC"); else -> what }

    fun channel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(android.app.NotificationChannel(CH, tr("놓친 알람", "Missed alarms"), NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) })
    }
    /** 울리지 못했거나 아무도 끄지 않은 알람을 말없이 넘기지 않음 */
    fun missed(ctx: Context, what: String, time: String, label: String, why: String, at: Long = System.currentTimeMillis()) {
        add(what, time, label, 0, at)
        val day = java.text.SimpleDateFormat("M/d", java.util.Locale.ROOT).format(java.util.Date(at))
        val n = NotificationCompat.Builder(ctx, CH).setSmallIcon(R.drawable.ic_stat).setContentTitle(tr("놓친 알람", "Missed alarm") + " · $day $time $label").setContentText(why).setStyle(NotificationCompat.BigTextStyle().bigText(why))
            .setAutoCancel(true).setContentIntent(Ringer.openApp(ctx)).build()
        runCatching { NotificationManagerCompat.from(ctx).notify(NOTE + (time + label).hashCode().and(0xFF), n) }
    }
}

/** 마지막 수단: 소리 파일을 하나도 못 열 때 (잠금을 풀기 전 · 지워진 소리) 알람 음량으로 삑삑 */
class Beeper : Runnable {
    private val main = Handler(Looper.getMainLooper()); private var tone: ToneGenerator? = null; @Volatile private var over = false
    fun start(): Beeper { tone = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 100) }.getOrNull(); main.post(this); return this }
    override fun run() { if (over) return; runCatching { tone?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 900) }; main.postDelayed(this, 1500) }
    fun stop() { over = true; main.removeCallbacks(this); runCatching { tone?.release() }; tone = null }
}
