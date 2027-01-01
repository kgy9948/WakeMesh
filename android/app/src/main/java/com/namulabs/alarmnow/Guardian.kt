package com.namulabs.alarmnow

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * 함께 지킴: PC 가 앞으로 이레 동안의 알람을 이 폰에 맡겨 둔다. 그 시각이 되고 45초가 지나도 PC 에서 울림이 오지 않으면
 * (PC 가 꺼짐 · 잠듦 · 인터넷 끊김) 이 폰이 대신 울린다. 거꾸로, 이 폰에서 만든 알람들도 PC 에 알려 둔다 (PC 에서 켠 사람만 씀).
 */
object Guardian {
    const val GRACE = 45_000L; const val LATE = 10 * 60_000L
    /** g = PC 가 붙인 회차 이름표, at = 이 폰의 시계로 울릴 때(ms), own = 이 폰이 대신 울린 것의 다시 알림 (기다리지 않음) */
    data class Item(val g: String, val at: Long, val label: String, val time: String, val own: Boolean = false) { val due get() = if (own) at else at + GRACE }
    var items by mutableStateOf<List<Item>>(emptyList()); private set
    private lateinit var p: SharedPreferences
    private var max = 600; private var snooze = 5; private var from = ""
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun init(ctx: Context) {
        p = Vault.open(ctx); max = p.getInt("plan.max", 600); snooze = p.getInt("plan.snooze", 5); from = p.getString("plan.from", "") ?: ""
        items = runCatching { JSONArray(p.getString("plan", "[]")).let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { Item(it.getString("g"), it.getLong("at"), it.optString("label"), it.optString("time"), it.optBoolean("own")) } } } }.getOrDefault(emptyList())
    }
    private fun save(l: List<Item>) {
        items = l.sortedBy { it.due }
        p.edit().putString("plan", JSONArray().apply { items.forEach { put(JSONObject().put("g", it.g).put("at", it.at).put("label", it.label).put("time", it.time).put("own", it.own)) } }.toString()).commit()
    }

    private fun done() = (p.getString("plan.done", "") ?: "").split('\n').filter { it.isNotEmpty() }
    /** PC 에서 울림이 왔거나 거기서 껐음: 이 회차는 더 지키지 않음 */
    fun seen(ctx: Context, g: String) {
        if (g.isEmpty()) return
        if (g !in done()) p.edit().putString("plan.done", (done() + g).takeLast(60).joinToString("\n")).commit()
        if (items.any { it.g == g && !it.own }) { save(items.filterNot { it.g == g && !it.own }); schedule(ctx) }
    }

    /** PC 가 보낸 목록. skew = PC 시계가 이 폰의 시계보다 앞선 만큼(초) */
    fun take(ctx: Context, m: JSONObject, skew: Long) {
        max = m.optInt("max", 600).coerceIn(60, 7200); snooze = m.optInt("snooze", 5).coerceIn(1, 60); from = Safe.clean(m.optString("from")).take(60)
        p.edit().putInt("plan.max", max).putInt("plan.snooze", snooze).putString("plan.from", from).apply()
        val a = m.optJSONArray("list") ?: JSONArray(); val gone = done().toSet(); val l = ArrayList<Item>()
        for (i in 0 until minOf(a.length(), 40)) a.optJSONObject(i)?.let { o -> val g = o.optString("g").take(80); val at = (o.optLong("at") - skew) * 1000; if (g.isNotEmpty() && g !in gone && '\n' !in g && at > System.currentTimeMillis() - GRACE) l += Item(g, at, Safe.clean(o.optString("label")).take(200), Safe.clean(o.optString("time")).take(10)) }
        save(l + items.filter { it.own }); schedule(ctx)
        if (Vault.unlocked(ctx)) Relay.send(JSONObject().put("t", "planok").put("n", if (Store.ringHere) l.size else 0))
    }
    fun clear(ctx: Context) { save(emptyList()); schedule(ctx) }

    private fun pi(ctx: Context) = PendingIntent.getBroadcast(ctx, 77, Intent(ctx, GuardReceiver::class.java).setAction("guard"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    /** 가장 가까운 하나만 시스템에 맡김 (울리거나 지나가면 다음 것) */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java); val n = items.minByOrNull { it.due }
        if (n == null) { runCatching { am.cancel(pi(ctx)) }; return }
        val at = maxOf(n.due, System.currentTimeMillis() + 500)
        runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx)) }.onFailure { runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx)) } }
    }

    /** 시각이 됨: 연결이 끊겨 PC 의 울림을 못 들었을 수 있으니 한 번 물어보고, 그래도 없으면 울림 */
    fun fire(ctx: Context, end: () -> Unit) {
        val now = System.currentTimeMillis(); if (items.none { it.due <= now }) { schedule(ctx); return end() }
        RingService.start(ctx)
        scope.launch {
            if (Vault.unlocked(ctx) && Store.paired) withTimeoutOrNull(7000) { runCatching { ListenService.poll(ctx) } }
            val t = System.currentTimeMillis(); val due = items.filter { it.due <= t }; save(items.filter { it.due > t })
            val late = due.filter { t - it.due > LATE }; val ring = due - late.toSet()
            if (Store.ringHere) {
                late.forEach { History.missed(ctx, "missed", it.time, it.label, tr("PC 도 폰도 꺼져 있었습니다", "Both the PC and the phone were off"), it.at) }
                ring.forEach {
                    if (!it.own) p.edit().putString("plan.done", (done() + it.g).takeLast(60).joinToString("\n")).commit()
                    val label = it.label.ifBlank { ctx.getString(R.string.alarm) }
                    Ringer.start(ctx, "gd-" + it.g + "-" + java.lang.Long.toString(t, 36), label, it.time, max, snooze, from.ifBlank { Store.pcName.ifBlank { "PC" } }, note = if (it.own) "" else tr("PC 가 울리지 못해 이 폰이 대신 울립니다", "The PC could not ring, so this phone rings instead"))
                    if (!it.own) { History.add("guard", it.time, label); if (Vault.unlocked(ctx)) Relay.send(JSONObject().put("t", "guarded").put("g", it.g).put("label", it.label).put("time", it.time)) }
                }
            }
            if (ring.isEmpty() || !Store.ringHere) if (Ringer.active == null) RingService.stop(ctx)
            schedule(ctx); end()
        }
    }
    /** 대신 울린 것의 다시 알림은 이 폰이 맡음 */
    fun snoozed(ctx: Context, r: Ringer.Ring) {
        val t = System.currentTimeMillis() + r.snooze * 60_000L
        save(items + Item("s" + java.lang.Long.toString(t, 36), t, r.label, java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).format(java.util.Date(t)), own = true)); schedule(ctx)
    }

    // ── 거꾸로: 이 폰에서 만든 알람들을 PC 에 알려 둠 (바뀔 때와 여섯 시간마다) ──
    private var sent = ""; private var sentAt = 0L
    fun tell(force: Boolean = false) {
        if (!Store.paired) return
        val now = System.currentTimeMillis(); val l = PhoneAlarms.list.filter { it.share }.flatMap { a -> var t = now; (0 until 8).mapNotNull { a.next(t)?.takeIf { n -> n < now + 7 * 86_400_000L }?.also { n -> t = n }?.let { n -> a to n } } }.distinctBy { it.first.id to it.second }.sortedBy { it.second }.take(20)
        val sig = l.joinToString("|") { PhoneAlarms.gOf(it.first.id, it.second) + it.first.label }
        if (!force && sig == sent && now - sentAt in 0..6 * 3600_000L) return
        sent = sig; sentAt = now
        Relay.send(JSONObject().put("t", "plan").put("cap", 1).put("list", JSONArray().apply { l.forEach { (a, n) -> put(JSONObject().put("g", PhoneAlarms.gOf(a.id, n)).put("at", n / 1000).put("label", a.label)) } }))
    }
}

class GuardReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) { val r = goAsync(); Guardian.fire(ctx.applicationContext ?: ctx) { runCatching { r.finish() } } }
}
