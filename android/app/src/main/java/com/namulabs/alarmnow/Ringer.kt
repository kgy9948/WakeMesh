package com.namulabs.alarmnow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject

/**
 * 폰에서 울리기: 알람 소리(USAGE_ALARM, 무음 모드에서도) + 진동 + 잠금 화면 위 전체 화면 알람 + 알림 버튼(끄기 · 다시 알림).
 * 알림은 폰과 이어진 워치(Wear OS · Galaxy Watch 등)로도 넘어가, 워치에서 진동하고 버튼으로 끌 수 있다.
 * 어디서든 끄면 PC 로 알리고(PC 가 다른 기기들도 멈춤), PC 에서 stop 이 오면 여기서도 멈춘다.
 */
object Ringer {
    const val CH_SERVICE = "service"
    const val CH_ALARM = "alarm"
    private const val NOTE_ID = 7

    /** 지금 울리는 알람 (없으면 null) — 알람 화면이 따라온다 */
    var active by mutableStateOf<Ring?>(null); private set
    /** more = 울리는 중에 함께 울리게 된 다른 알람 (나중 것이 먼저 것을 말없이 지우지 않게) */
    data class Ring(val id: String, val label: String, val time: String, val snooze: Int, val from: String, val note: String = "", val at: Long = System.currentTimeMillis(), val more: List<Ring> = emptyList()) {
        val all get() = listOf(this) + more
        /** 화면 · 알림에 보일 이름 */
        val text get() = label + more.joinToString("") { "\n+ ${it.time} ${it.label}" }
    }
    fun find(id: String) = active?.all?.firstOrNull { it.id == id }
    private val over = LinkedHashSet<String>()      // 이미 끝낸 것 (늦게 온 같은 울림에 다시 울리지 않게)
    private var beeper: Beeper? = null

    private var player: MediaPlayer? = null
    private var wake: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())
    private var timeout: Runnable? = null
    private var fader: Runnable? = null
    private var flasher: Runnable? = null
    private var shake: android.hardware.SensorEventListener? = null

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, tr("연결 유지", "Keeping the link"), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        nm.createNotificationChannel(NotificationChannel(CH_ALARM, tr("알람", "Alarm"), NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)   // 소리는 앱이 알람 음량으로 직접 (무음 모드에서도 울리게)
            enableVibration(true); vibrationPattern = longArrayOf(0, 600, 400, 600)   // 워치로 넘어갈 때의 진동
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
        })
    }

    fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun action(ctx: Context, what: String, req: Int): PendingIntent = PendingIntent.getBroadcast(ctx, req,
        Intent(ctx, ActionReceiver::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun start(ctx: Context, id: String, label: String, time: String, maxSeconds: Int, snooze: Int, from: String = Store.pcName, sound: String = "", vibrate: Boolean = Store.vibrate, note: String = "", chain: Int = 0) {
        main.post {
            if (find(id) != null || id in over) return@post
            active?.let { was ->
                // 이미 울리는 중: 소리는 그대로 두고 이름만 더함. 시간은 처음부터 다시
                active = was.copy(more = was.more + Ring(id, label.ifBlank { ctx.getString(R.string.alarm) }, time, snooze.coerceIn(1, 60), from, note))
                show(ctx, active!!); armTimeout(ctx, maxSeconds); return@post
            }
            stopSound(ctx)
            runCatching { Labs.ringStarted(ctx) }   // 🧪 알람 음량 보장 · 방해 금지 잠깐 풀기 (켜 둔 것만)
            val r = Ring(id, label.ifBlank { ctx.getString(R.string.alarm) }, time, snooze.coerceIn(1, 60), from, note)
            active = r
            Store.saveLast("${r.time} ${r.label}")
            wake = (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WakeMesh:ring").apply { setReferenceCounted(false); acquire(maxSeconds.coerceIn(30, 7200) * 1000L) }
            // 소리
            runCatching {
                val def = RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                val want = sound.ifBlank { Store.sound }
                fun play(u: android.net.Uri) = MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    setDataSource(ctx, u); isLooping = true; prepare()
                }
                // 고른 소리를 못 열면(지워진 파일 등) 기본 알람 소리
                player = (if (want.isNotBlank()) runCatching { play(android.net.Uri.parse(want)) }.getOrNull() else null) ?: play(def)
                // 점점 크게: 12 % 에서 시작해 fade 초 동안
                val fadeMs = Store.fade * 1000L
                if (fadeMs > 0) {
                    val t0 = android.os.SystemClock.uptimeMillis()
                    player?.setVolume(0.12f, 0.12f)
                    fader = object : Runnable { override fun run() {
                        val k = ((android.os.SystemClock.uptimeMillis() - t0).toFloat() / fadeMs).coerceIn(0f, 1f)
                        val v = 0.12f + 0.88f * k * k
                        runCatching { player?.setVolume(v, v) }
                        if (k < 1f) main.postDelayed(this, 250)
                    } }.also { main.postDelayed(it, 250) }
                }
                player?.start()
            }
            if (player?.isPlaying != true) { runCatching { player?.release() }; player = null; beeper = Beeper().start() }      // 아무 소리도 못 열었으면 삑삑이라도
            // 진동
            if (vibrate) runCatching { vibrator(ctx).vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 600), 0)) }
            show(ctx, r); armTimeout(ctx, maxSeconds)
            if (chain > 0) { louder = Runnable { louder(ctx) }.also { main.postDelayed(it, chain * 60_000L) } }
            if (Store.labFlash) startFlash(ctx)
            if (Store.labShake) startShake(ctx)
        }
    }
    private var louder: Runnable? = null
    /** 늦잠 사슬: 아무도 끄지 않음 → 점점 크게를 건너뛰고 가장 크게, PC 와 다른 기기도 */
    private fun louder(ctx: Context) {
        val r = active ?: return; fader?.let { main.removeCallbacks(it) }; fader = null; runCatching { player?.setVolume(1f, 1f) }
        r.all.filter { it.id.startsWith("pa-") }.forEach { PhoneAlarms.share(it) }
        active = r.copy(note = tr("아무도 끄지 않아 연결된 모든 곳에서 울리는 중입니다", "Nobody turned it off, so every linked device is ringing"))
    }
    private fun armTimeout(ctx: Context, maxSeconds: Int) {
        val ms = maxSeconds.coerceIn(30, 7200) * 1000L
        runCatching { wake?.acquire(ms) }
        timeout?.let { main.removeCallbacks(it) }
        timeout = Runnable {
            active?.all?.filterNot { it.id.startsWith("local") }?.forEach { History.missed(ctx, "silent", it.time, it.label, tr("울렸지만 아무도 끄지 않았습니다", "It rang, but nobody turned it off")) }
            stop(ctx, active?.id, reply = false, what = "")
        }.also { main.postDelayed(it, ms) }
    }

    /** 알림 (잠금 화면 위 전체 화면 + 버튼) 과 알람 화면 */
    private fun show(ctx: Context, r: Ring) {
            val full = PendingIntent.getActivity(ctx, 1, Intent(ctx, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(ctx, CH_ALARM)
                .setSmallIcon(R.drawable.ic_stat).setContentTitle("${r.time}  ${r.label}").setContentText((if (r.more.isEmpty()) "" else r.more.joinToString(" · ") { "+ ${it.time} ${it.label}" } + " · ") + r.note.ifBlank { ctx.getString(R.string.alarm_of, r.from) })
                .setCategory(NotificationCompat.CATEGORY_ALARM).setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true).setAutoCancel(false).setFullScreenIntent(full, true).setContentIntent(full)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .apply { if (!Store.labLight) addAction(0, tr("끄기", "Turn off"), action(ctx, "dismiss", 2)) }      // 🧪 불을 켜야 꺼지게 했으면 알람 화면에서만
                .addAction(0, tr("${r.snooze}분 뒤 다시", "Again in ${r.snooze} min"), action(ctx, "snooze", 3))
                .build()
            runCatching { NotificationManagerCompat.from(ctx).notify(NOTE_ID, n) }
            // 잠금이 풀려 있으면 바로 알람 화면 (전체 화면 알림은 잠금 화면 · 화면 꺼짐에서만 뜨는 기기가 있음)
            runCatching { ctx.startActivity(Intent(ctx, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    // 🧪 손전등 깜빡이기 (카메라 권한 없이 setTorchMode)
    private fun startFlash(ctx: Context) {
        val cm = ctx.getSystemService(android.hardware.camera2.CameraManager::class.java) ?: return
        val cam = runCatching { cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } }.getOrNull() ?: return
        var lit = false
        flasher = object : Runnable { override fun run() {
            lit = !lit
            runCatching { cm.setTorchMode(cam, lit) }
            main.postDelayed(this, if (lit) 300 else 700)
        } }.also { main.post(it) }
        flashCam = cam
    }
    private var flashCam: String? = null

    // 🧪 흔들어서 다시 알림 (가속도 2.6g 이상을 두 번)
    private fun startShake(ctx: Context) {
        val sm = ctx.getSystemService(android.hardware.SensorManager::class.java) ?: return
        val acc = sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) ?: return
        var hits = 0; var lastHit = 0L
        val t0 = android.os.SystemClock.uptimeMillis()
        shake = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                val g = Math.sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble()) / 9.81
                val now = android.os.SystemClock.uptimeMillis()
                if (g < 2.6 || now - t0 < 1500) return   // 울리자마자 집어 드는 것은 무시
                if (now - lastHit > 1200) hits = 0
                if (now - lastHit > 150) { hits++; lastHit = now }
                if (hits >= 2) { hits = 0; reply(ctx, "snooze") }
            }
            override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
        }.also { sm.registerListener(it, acc, android.hardware.SensorManager.SENSOR_DELAY_GAME, main) }
    }

    /** 끄기 · 다시 알림 (폰 · 워치에서 누름) → PC 로 알리고 멈춤 */
    fun reply(ctx: Context, what: String) {
        val r = active ?: return
        r.all.forEach {
            if (!it.id.startsWith("local")) Relay.send(JSONObject().put("t", what).put("id", it.id).put("dev", Relay.deviceName))
            if (what == "snooze" && it.id.startsWith("pa-")) PhoneAlarms.snooze(ctx, it.id, it.snooze)   // 이 폰 알람의 다시 알림은 이 폰이 맡음
            if (what == "snooze" && it.id.startsWith("gd-")) Guardian.snoozed(ctx, it)
        }
        if (what == "dismiss") Labs.afterDismiss(ctx, r.id)
        stop(ctx, r.id, reply = false, what = if (what == "snooze") "snooze" else "off")
    }

    /** what = 기록에 남길 것 ("" = 남기지 않음) */
    fun stop(ctx: Context, id: String?, reply: Boolean, what: String = "off") {
        main.post {
            val r = active ?: return@post
            if (id != null && find(id) == null) return@post
            r.all.forEach { if (!it.id.startsWith("local")) over.add(it.id); if (what.isNotEmpty() && !it.id.startsWith("local")) History.add(what, it.time, it.label, ((System.currentTimeMillis() - it.at) / 1000).coerceIn(0, 100_000).toInt()) }; while (over.size > 200) over.remove(over.first())
            louder?.let { main.removeCallbacks(it) }; louder = null
            if (reply && !r.id.startsWith("local")) Relay.send(JSONObject().put("t", "dismiss").put("id", r.id).put("dev", Relay.deviceName))
            active = null
            stopSound(ctx)
            runCatching { Labs.ringEnded(ctx) }
            RingService.stop(ctx)
            runCatching { NotificationManagerCompat.from(ctx).cancel(NOTE_ID) }
        }
    }

    private fun stopSound(ctx: Context) {
        timeout?.let { main.removeCallbacks(it) }; timeout = null
        fader?.let { main.removeCallbacks(it) }; fader = null
        flasher?.let { main.removeCallbacks(it) }; flasher = null
        flashCam?.let { c -> runCatching { ctx.getSystemService(android.hardware.camera2.CameraManager::class.java).setTorchMode(c, false) } }; flashCam = null
        shake?.let { l -> runCatching { ctx.getSystemService(android.hardware.SensorManager::class.java).unregisterListener(l) } }; shake = null
        beeper?.stop(); beeper = null
        runCatching { player?.stop() }; runCatching { player?.release() }; player = null
        runCatching { vibrator(ctx).cancel() }
        runCatching { if (wake?.isHeld == true) wake?.release() }; wake = null
    }

    private fun vibrator(ctx: Context): Vibrator =
        if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") (ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
}

/** 알림의 '끄기' · '다시 알림' 버튼 (폰 · 워치) */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) { "dismiss", "snooze" -> Ringer.reply(ctx, intent.action!!) }
    }
}
