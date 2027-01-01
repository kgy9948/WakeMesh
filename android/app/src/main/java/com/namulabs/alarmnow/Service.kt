package com.namulabs.alarmnow

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 중계 서버(ntfy)의 비밀 토픽(PC → 폰)을 계속 구독한다. 줄마다 JSON 이벤트, 45초마다 keepalive.
 * 알람(ring)이 오면 Ringer 가 울리고, stop 이 오면 멈춘다. 끊기면 점점 늦게 다시 붙고, 네트워크가 바뀌면 바로 다시 붙는다.
 */
class ListenService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var call: okhttp3.Call? = null
    private val http = OkHttpClient.Builder().readTimeout(100, TimeUnit.SECONDS).connectTimeout(15, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    private var netCb: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = NotificationCompat.Builder(this, Ringer.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat).setContentTitle(tr("WakeMesh 대기 중", "WakeMesh is standing by"))
            .setContentText(if (Store.pcName.isNotEmpty()) tr("${Store.pcName} 와 알람을 함께 울립니다", "Rings together with ${Store.pcName}") else tr("PC 와 연결해 주세요", "Link your PC"))
            .setOngoing(true).setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(Ringer.openApp(this)).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
        if (!Store.paired && Vault.unlocked(this)) Store.init(this)      // 잠금을 풀기 전에 켜졌던 앱이면 이제 연결 정보를 읽음
        if (!Store.paired) { stopSelf(); return START_NOT_STICKY }
        restart()
        if (netCb == null) {
            val cm = getSystemService(ConnectivityManager::class.java)
            netCb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { if (!Store.connected) restart() }
            }.also { runCatching { cm.registerDefaultNetworkCallback(it) } }
        }
        return START_STICKY
    }

    private fun restart() {
        call?.cancel(); job?.cancel()
        job = scope.launch { loop() }
    }

    private suspend fun loop() {
        var wait = 2_000L
        while (currentCoroutineContext().isActive && Store.paired) {
            try {
                val since = Store.lastId ?: Store.pairedAt.toString()
                val req = Request.Builder().url("${Store.server}/${Store.down}/json?since=$since").header("User-Agent", "WakeMesh-Android").build()
                Store.status = tr("연결 중…", "Connecting…")
                val c = http.newCall(req); call = c
                c.execute().use { res ->
                    if (!res.isSuccessful) throw java.io.IOException("HTTP ${res.code}")
                    Store.connected = true; Store.status = tr("연결됨", "Connected"); wait = 2_000L; hi()
                    val src = res.body!!.source()
                    while (currentCoroutineContext().isActive) {
                        val line = src.readUtf8LineStrict(Safe.MAX_LINE)      // 끝없이 긴 줄은 끊고 다시 연결
                        if (line.isBlank()) continue
                        event(this@ListenService, line)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Store.status = tr("다시 연결 대기", "Waiting to reconnect") + " (${e.javaClass.simpleName})" }
            Store.connected = false
            delay(wait); wait = (wait * 2).coerceAtMost(60_000L)
        }
    }

    override fun onDestroy() {
        call?.cancel(); scope.cancel()
        netCb?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        Store.connected = false
        super.onDestroy()
    }

    companion object {
        /** 중계 서버의 시계 - 이 폰의 시계 (초). 메시지가 얼마나 묵었는지를 두 기기의 시계가 아니라 서버의 시계로 잼: PC 와 폰의 시계가 몇 분 어긋나도 알람을 버리지 않게 */
        @Volatile private var off: Long? = null
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private val stopped = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
        private var hiAt = 0L
        /** 이 앱이 할 수 있는 것을 PC 에 알림 (함께 지킴 = 1) */
        private fun hi() {
            val t = android.os.SystemClock.elapsedRealtime(); if (hiAt != 0L && t - hiAt < 12 * 3600_000L) { Guardian.tell(); return }
            hiAt = t; Relay.send(JSONObject().put("t", "hi").put("cap", 1)); Guardian.tell(force = true)
        }

        /** 지금까지 쌓인 것만 한 번 물어봄 (듣는 연결이 끊겨 있었을 때) */
        fun poll(ctx: Context) {
            val http = OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS).build()
            http.newCall(Request.Builder().url("${Store.server}/${Store.down}/json?poll=1&since=${Store.lastId ?: Store.pairedAt.toString()}").header("User-Agent", "WakeMesh-Android").build()).execute().use { r ->
                if (!r.isSuccessful) return; val s = r.body!!.source(); while (!s.exhausted()) { val line = s.readUtf8LineStrict(Safe.MAX_LINE); if (line.isNotBlank()) event(ctx, line) }
            }
        }

        private val seen = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
        private fun event(ctx: Context, line: String) {
            val ev = runCatching { Safe.json(line) }.getOrNull() ?: return
            val here = System.currentTimeMillis() / 1000; val at = ev.optLong("time")
            if (ev.optString("event") != "message") { if (at > 1_000_000_000L) off = at - here; return }
            val eid = ev.optString("id"); val key = Store.key ?: return; val msg = ev.optString("message")
            val m = Crypto.open(msg, key)
            Store.lastId = eid
            if (m == null) return   // 다른 키 · 깨진 메시지
            synchronized(seen) { if (!seen.add(msg)) return; if (seen.size > 300) seen.remove(seen.first()) }      // 같은 메시지를 다시 흘려보내도 두 번 듣지 않음
            val age = if (at > 1_000_000_000L && off != null) (here + off!! - at).coerceAtLeast(0) else 0
            val id = m.optString("id").take(120); val g = m.optString("g").take(80)
            when (m.optString("t")) {
                "ring" -> {
                    Guardian.seen(ctx, g)
                    if (!Store.ringHere) return
                    val label = Safe.clean(m.optString("label")).take(200); val time = Safe.clean(m.optString("time")).take(10); val max = m.optInt("max", 600)
                    val go = { Ringer.start(ctx, id, label, time, max, m.optInt("snooze", 5), Safe.clean(m.optString("from")).take(60).ifBlank { Store.pcName }) }
                    // 묵은 것이면 바로 뒤에 '끔' 이 따라오는지 보고. 너무 늦었으면 울리는 대신 놓쳤다고 알림
                    if (age < 15) go() else main.postDelayed({
                        if (id !in stopped) { if (age < max.coerceIn(60, 7200)) go() else History.missed(ctx, "missed", time, label, tr("PC 에서 울렸을 때 이 폰은 꺼져 있었거나 인터넷에 연결되어 있지 않았습니다", "This phone was off or not online when the PC rang"), System.currentTimeMillis() - age * 1000) }
                    }, 2500)
                }
                "stop" -> {
                    stopped.add(id); if (stopped.size > 200) synchronized(stopped) { stopped.remove(stopped.first()) }
                    Guardian.seen(ctx, g)
                    val r = Ringer.find(id); val sn = m.optBoolean("snooze")
                    if (sn && r != null) Ringer.active?.all?.filter { it.id.startsWith("pa-") }?.forEach { PhoneAlarms.snooze(ctx, it.id, it.snooze) }   // 이 폰 알람을 다른 곳에서 '다시 알림'
                    if (!sn && r != null) Labs.afterDismiss(ctx, id)   // 🧪 다른 곳에서 끔 → 일어났는지 확인
                    Ringer.stop(ctx, id, reply = false, what = if (sn) "snooze" else "off"); AlarmWatch.remoteStop(id, sn)
                }
                "next" -> Store.savePcNext(m.optLong("at"), Safe.clean(m.optString("label")).take(200), Safe.clean(m.optString("time")).take(10))
                // PC 의 시계가 이 폰과 어긋난 만큼: 보낸 순간의 PC 시각(ts) - 그 순간의 이 폰 시각
                "plan" -> { val skew = if (at > 1_000_000_000L && off != null) m.optLong("ts") - (at - off!!) else 0L; Guardian.take(ctx, m, if (skew in -3..3) 0 else skew) }
                "unpair" -> { Store.unpair(); Guardian.clear(ctx); stop(ctx) }
            }
        }

        fun start(ctx: Context) {
            if (!Store.paired) return
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, ListenService::class.java)) }
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, ListenService::class.java)) }
    }
}

/** 켜진 직후(잠금을 풀기 전에도) · 잠금을 처음 풀었을 때 · 앱이 바뀐 뒤: 알람을 다시 맡기고 그동안 지나간 것을 봄 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) { val c = ctx.applicationContext ?: ctx; if (Vault.unlocked(c)) App.load(c) else { PhoneAlarms.schedule(c); Guardian.schedule(c) }; ListenService.start(c) }
}
