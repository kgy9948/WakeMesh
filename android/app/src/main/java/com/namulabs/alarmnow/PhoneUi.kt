package com.namulabs.alarmnow

import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/** 요일 글 (한 번 · 매일 · 평일 · 주말 · 월 수 금) */
@Composable
fun daysText(days: Int): String {
    val names = stringResource(R.string.days_short).split(',')
    return when (days) {
        0 -> stringResource(R.string.once); 127 -> stringResource(R.string.every_day)
        31 -> stringResource(R.string.weekdays); 96 -> stringResource(R.string.weekends)
        else -> (0..6).filter { days and (1 shl it) != 0 }.joinToString(" ") { names[it] }
    }
}

private fun whenText(ms: Long): String {
    val df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    return df.format(Date(ms))
}

/** 이 폰에서 만든 알람 목록 + 추가 */
@Composable
fun PhoneAlarmsCard() {
    val p = LocalPal.current
    val ctx = LocalContext.current
    var editing by remember { mutableStateOf<PAlarm?>(null) }
    NowCard(stringResource(R.string.phone_alarms), stringResource(R.string.phone_alarms_sub)) {
        val list = PhoneAlarms.list
        if (list.isEmpty()) Text(stringResource(R.string.phone_alarms_empty), fontSize = 13.sp, color = p.sub)
        val now = System.currentTimeMillis()
        list.forEach { a ->
            Row(Modifier.fillMaxWidth().clickable { editing = a }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(a.timeText, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = if (a.on) p.text else p.sub)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.label.ifBlank { stringResource(R.string.alarm) }, color = if (a.on) p.text else p.sub, fontSize = 15.sp)
                    val sub = buildString {
                        append(if (a.days == 0 && a.date.isNotEmpty()) a.date else daysText(a.days)); if (a.chain > 0) append(" · " + tr("${a.chain}분 안 끄면 모두", "all after ${a.chain} min"))
                        if (a.snoozeAt > now) append(" · " + stringResource(R.string.snooze_until, whenText(a.snoozeAt)))
                        else a.next(now)?.let { append(" · " + stringResource(R.string.next_in, whenText(it))) }
                    }
                    Text(sub, fontSize = 12.sp, color = p.sub)
                }
                Switch(a.on, { on -> PhoneAlarms.put(ctx, a.copy(on = on, snoozeAt = 0)) })
            }
        }
        NowButton(stringResource(R.string.add_alarm), primary = true) {
            val c = java.util.Calendar.getInstance().apply { add(java.util.Calendar.HOUR_OF_DAY, 1) }
            editing = PAlarm(hour = c.get(java.util.Calendar.HOUR_OF_DAY), minute = 0, id = "")
        }
        if (!Store.paired && list.isNotEmpty()) Text(stringResource(R.string.not_paired_note), fontSize = 12.sp, color = p.sub)
    }
    editing?.let { e -> AlarmEditor(e) { editing = null } }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AlarmEditor(start: PAlarm, close: () -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val isNew = start.id.isEmpty()
    val time = rememberTimePickerState(start.hour, start.minute, is24Hour = true)
    var days by remember { mutableIntStateOf(start.days) }
    var label by remember { mutableStateOf(start.label) }
    var vib by remember { mutableStateOf(start.vibrate) }
    var share by remember { mutableStateOf(start.share) }
    var date by remember { mutableStateOf(start.date) }
    var chain by remember { mutableIntStateOf(start.chain) }
    var pickDay by remember { mutableStateOf(false) }
    var sound by remember { mutableStateOf(start.sound) }
    var askDelete by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            @Suppress("DEPRECATION") val u = res.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            sound = u?.toString() ?: ""
        }
    }
    val names = stringResource(R.string.days_short).split(',')
    AlertDialog(onDismissRequest = close,
        title = { Text(stringResource(if (isNew) R.string.new_alarm else R.string.edit_alarm)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TimeInput(time)
                Text(stringResource(R.string.repeat), color = p.text)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    names.forEachIndexed { i, n -> FilterChip(days and (1 shl i) != 0, { days = days xor (1 shl i); date = "" }, label = { Text(n) }) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(0 to R.string.once, 127 to R.string.every_day, 31 to R.string.weekdays, 96 to R.string.weekends).forEach { (m, s) ->
                        AssistChip({ days = m; if (m != 0) date = "" }, label = { Text(stringResource(s)) })
                    }
                }
                if (days == 0) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("날짜", "Date") + ": " + date.ifEmpty { tr("다음에 그 시각이 될 때", "next time it is this time") }, Modifier.weight(1f), color = p.text, fontSize = 14.sp)
                    if (date.isNotEmpty()) TextButton({ date = "" }) { Text(tr("비우기", "Clear")) }
                    TextButton({ pickDay = true }) { Text(stringResource(R.string.pick_sound)) }
                }
                OutlinedTextField(label, { label = it.take(60) }, label = { Text(stringResource(R.string.label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.sound) + ": " + soundName(ctx, sound, true), Modifier.weight(1f), color = p.text, fontSize = 14.sp)
                    TextButton({ picker.launch(ringtonePicker(sound)) }) { Text(stringResource(R.string.pick_sound)) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.vibrate), Modifier.weight(1f), color = p.text); Switch(vib, { vib = it }) }
                Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.ring_others), Modifier.weight(1f), color = p.text); Switch(share, { share = it }) }
                if (share) {
                    Text(tr("늦잠 사슬: 처음에는 이 폰만 울리고, 이만큼 안 끄면 모두 크게", "Chain: only this phone rings at first; if nobody turns it off, every device rings loudly after"), color = p.text, fontSize = 14.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) { listOf(0, 1, 2, 3, 5, 10).forEach { m -> FilterChip(chain == m, { chain = m }, label = { Text(if (m == 0) tr("처음부터 모두", "All at once") else stringResource(R.string.min_n, m)) }) } }
                }
                if (!isNew) TextButton({ askDelete = true }) { Text(stringResource(R.string.delete), color = p.danger) }
            }
        },
        confirmButton = {
            TextButton({
                val base = if (isNew) PAlarm() else start
                val made = base.copy(date = if (days == 0) date else "", chain = if (share) chain else 0, snoozeAt = 0, on = true, hour = time.hour, minute = time.minute, days = days)
                if (made.next(System.currentTimeMillis()) == null) android.widget.Toast.makeText(ctx, tr("이미 지난 시각입니다", "That time has already passed"), android.widget.Toast.LENGTH_SHORT).show()
                else { PhoneAlarms.put(ctx, made.copy(hour = time.hour, minute = time.minute, days = days, label = label.trim(), vibrate = vib, share = share, sound = sound, on = true, snoozeAt = 0))
                close() }
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } })
    if (pickDay) {
        val st = rememberDatePickerState()
        DatePickerDialog({ pickDay = false }, { TextButton({ st.selectedDateMillis?.let { date = dayOf(it); days = 0 }; pickDay = false }) { Text(stringResource(R.string.save)) } }) { DatePicker(st) }
    }
    if (askDelete) AlertDialog(onDismissRequest = { askDelete = false },
        text = { Text(stringResource(R.string.delete_q)) },
        confirmButton = { TextButton({ PhoneAlarms.remove(ctx, start); askDelete = false; close() }) { Text(stringResource(R.string.delete), color = p.danger) } },
        dismissButton = { TextButton({ askDelete = false }) { Text(stringResource(R.string.cancel)) } })
}

private fun ringtonePicker(current: String) = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
    .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
    .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, if (current.isBlank()) null else Uri.parse(current))

private fun soundName(ctx: android.content.Context, uri: String, perAlarm: Boolean): String {
    if (uri.isBlank()) return ctx.getString(if (perAlarm) R.string.sound_default else R.string.sound_phone_default)
    return runCatching { RingtoneManager.getRingtone(ctx, Uri.parse(uri))?.getTitle(ctx) }.getOrNull() ?: uri.substringAfterLast('/')
}

/** 알람 소리 · 점점 크게 · 다시 알림 (설정 카드 안) */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoundSettings() {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            @Suppress("DEPRECATION") val u = res.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            Store.saveSound(u?.toString() ?: "")
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.alarm_sound) + ": " + soundName(ctx, Store.sound, false), Modifier.weight(1f), color = p.text)
        TextButton({ picker.launch(ringtonePicker(Store.sound)) }) { Text(stringResource(R.string.pick_sound)) }
    }
    Text(stringResource(R.string.fade_in), color = p.text)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(0, 15, 30, 60).forEach { s -> FilterChip(Store.fade == s, { Store.saveFade(s) }, label = { Text(if (s == 0) stringResource(R.string.off) else stringResource(R.string.sec_n, s)) }) }
    }
    Text(stringResource(R.string.snooze_min), color = p.text)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(5, 10, 15).forEach { m -> FilterChip(Store.snooze == m, { Store.saveSnooze(m) }, label = { Text(stringResource(R.string.min_n, m)) }) }
    }
}

/** DatePicker 의 값(UTC 자정) → yyyy-MM-dd */
private fun dayOf(ms: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(Date(ms))

/** 쉬는 날: 이 폰의 반복 알람이 울리지 않는 기간 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DaysOffCard() {
    val p = LocalPal.current; val ctx = LocalContext.current; var add by remember { mutableStateOf(false) }
    val today = DaysOff.text(java.util.Calendar.getInstance()); val l = DaysOff.list.filter { it.second >= today }
    if (PhoneAlarms.list.none { it.days != 0 } && l.isEmpty()) return
    NowCard(tr("쉬는 날", "Days off"), tr("정한 기간에는 이 폰의 반복 알람이 울리지 않습니다 (한 번 알람은 울림). 지나면 저절로 다시 울립니다.", "Repeating alarms of this phone stay silent in these days (one-time alarms still ring). Afterwards they ring again by themselves.")) {
        l.forEach { d -> Row(verticalAlignment = Alignment.CenterVertically) { Text(if (d.first == d.second) d.first else d.first + " ~ " + d.second, Modifier.weight(1f), color = p.text); TextButton({ DaysOff.set(ctx, DaysOff.list - d) }) { Text(stringResource(R.string.delete), color = p.danger) } } }
        NowButton(tr("기간 더하기", "Add days")) { add = true }
    }
    if (add) {
        val st = rememberDateRangePickerState()
        DatePickerDialog({ add = false }, { TextButton({ st.selectedStartDateMillis?.let { a -> DaysOff.set(ctx, DaysOff.list + (dayOf(a) to dayOf(st.selectedEndDateMillis ?: a))) }; add = false }, enabled = st.selectedStartDateMillis != null) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton({ add = false }) { Text(stringResource(R.string.cancel)) } }) { DateRangePicker(st, Modifier.weight(1f), title = { Text(tr("첫날과 마지막 날을 누르세요", "Tap the first and the last day"), Modifier.padding(start = 24.dp, top = 16.dp), color = p.text) }) }
    }
}

/** 울림 기록 (이 폰) */
@Composable
fun HistoryCard() {
    val p = LocalPal.current; val l = History.list; if (l.isEmpty()) return; var all by remember { mutableStateOf(false) }
    val week = l.filter { it.at > System.currentTimeMillis() - 7 * 86_400_000L }; val bad = week.count { it.what == "missed" || it.what == "silent" }; val off = week.filter { it.what == "off" }.map { it.secs }.sorted()
    NowCard(tr("울림 기록", "Ring history"), tr("최근 7일: 울림 ${off.size}번 · 다시 알림 ${week.count { it.what == "snooze" }}번 · 놓침 ${bad}번", "Last 7 days: rang ${off.size} · snoozed ${week.count { it.what == "snooze" }} · missed $bad") + (if (off.isEmpty()) "" else tr(" · 끄기까지 보통 ${off[off.size / 2]}초", " · usually off after ${off[off.size / 2]} s"))) {
        l.reversed().take(if (all) 100 else 4).forEach { x ->
            Text(java.text.SimpleDateFormat("M/d", java.util.Locale.ROOT).format(Date(x.at)) + " " + x.time + "  " + x.label.ifBlank { stringResource(R.string.alarm) } + " — " + History.name(x.what) + (if (x.what == "off" || x.what == "snooze") " · " + stringResource(R.string.sec_n, x.secs) else ""), fontSize = 13.sp, color = if (x.what == "missed" || x.what == "silent") p.danger else p.sub)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { if (l.size > 4) NowButton(if (all) tr("접기", "Less") else tr("모두 보기", "Show all")) { all = !all }; NowButton(tr("기록 지우기", "Clear history")) { History.clear() } }
        Text(tr("이 폰에만 남습니다.", "Stays on this phone only."), fontSize = 12.sp, color = p.sub)
    }
}

/** 새 버전 카드 (있을 때만) */
@Composable
fun UpdateCard(ctx: android.content.Context) {
    val p = LocalPal.current; val scope = rememberCoroutineScope(); val r = UpdateCheck.offer ?: return
    NowCard(stringResource(R.string.upd_title, r.versionText), stringResource(R.string.upd_now, UpdateCheck.current(ctx))) {
        if (r.notes.isNotBlank()) Text(r.notes.take(1200), fontSize = 13.sp, color = p.sub, maxLines = 12)
        if (UpdateCheck.progress >= 0) LinearProgressIndicator(progress = { UpdateCheck.progress / 100f }, Modifier.fillMaxWidth())
        UpdateCheck.status?.let { Text(it, fontSize = 13.sp, color = p.sub) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NowButton(if (UpdateCheck.progress >= 0) stringResource(R.string.upd_downloading, UpdateCheck.progress) else stringResource(R.string.upd_install), primary = true) { AfterUpdate.ask(ctx); scope.launch { UpdateCheck.downloadAndInstall(ctx, r) } }
            NowButton(tr("나중에", "Later")) { UpdateCheck.later(r) }
        }
    }
}
@Composable
fun UpdateSettings(ctx: android.content.Context) {
    val p = LocalPal.current; val scope = rememberCoroutineScope(); var again by remember { mutableStateOf(AfterUpdate.on(ctx)) }
    NowCard(tr("업데이트", "Updates"), tr("지금 버전 ${UpdateCheck.current(ctx)} · 받은 파일은 확인 값(SHA-256)과 서명이 맞을 때만 설치합니다.", "Version ${UpdateCheck.current(ctx)} · a download is installed only if its SHA-256 and signature match.")) {
        Row(verticalAlignment = Alignment.CenterVertically) { Text(tr("하루에 한 번 새 버전 확인", "Check for a new version once a day"), Modifier.weight(1f), color = p.text); Switch(UpdateCheck.auto, { UpdateCheck.changeAuto(it) }) }
        Row(verticalAlignment = Alignment.CenterVertically) { Text(tr("업데이트한 뒤 다시 켜기", "Reopen after updating"), Modifier.weight(1f), color = p.text); Switch(again, { again = it; AfterUpdate.setOn(ctx, it) }) }
        NowButton(if (UpdateCheck.checking) tr("확인 중…", "Checking…") else tr("지금 확인", "Check now")) { if (!UpdateCheck.checking) scope.launch { UpdateCheck.autoCheck(ctx, force = true) } }
        if (UpdateCheck.offer == null) UpdateCheck.status?.let { Text(it, fontSize = 13.sp, color = p.sub) }
    }
}

/** PC 가 알려 준 '이 폰에서 울릴 PC 다음 알람' */
@Composable
fun PcNextLine() {
    val p = LocalPal.current
    // 옛 PC 버전은 알려 주지 않으므로, 받은 적이 없으면 아무것도 표시하지 않음
    if (Store.pcNextAt > 0 && Store.pcNextAt * 1000 > System.currentTimeMillis())
        Text(stringResource(R.string.pc_next, whenText(Store.pcNextAt * 1000) + " " + Store.pcNextLabel), fontSize = 13.sp, color = p.sub)
}

/** 🧪 실험실 */
@Composable
fun LabsCard() {
    val p = LocalPal.current
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2000); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick
    var warn by remember { mutableStateOf<String?>(null) }   // 경고를 띄울 실험 기능 키
    var revert by remember { mutableStateOf(false) }
    @Composable
    fun LabRow(key: String, title: Int, desc: Int, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit = { Store.saveLab(key, it) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(title), color = if (enabled) p.text else p.sub)
                Text(stringResource(desc), fontSize = 12.sp, color = p.sub)
            }
            Switch(on, onChange, enabled = enabled)
        }
    }
    NowCard(stringResource(R.string.labs)) {
        Text("⚠ " + stringResource(R.string.labs_warn), fontSize = 13.sp, color = p.accent, fontWeight = FontWeight.Bold)
        listOf(Triple("lab.shake", R.string.lab_shake, R.string.lab_shake_desc) to Store.labShake,
            Triple("lab.flash", R.string.lab_flash, R.string.lab_flash_desc) to Store.labFlash,
            Triple("lab.bright", R.string.lab_bright, R.string.lab_bright_desc) to Store.labBright, Triple("lab.light", R.string.lab_light, R.string.lab_light_desc) to Store.labLight).forEach { (t, on) ->
            LabRow(t.first, t.second, t.third, on)
        }
        LabRow(Labs.WAKE, R.string.lab_wake, R.string.lab_wake_desc, Store.labWake) { Store.saveLab(Labs.WAKE, it); if (!it) Labs.cancelWakeCheck(ctx) }

        // ── 시스템 값을 바꾸는 것 (켤 때 경고 · 울리는 동안만 · 끝나면 되돌림) ──
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        Text("⚠ " + stringResource(R.string.labs_sys_warn), fontSize = 13.sp, color = p.accent, fontWeight = FontWeight.Bold)
        LabRow(Labs.VOL, R.string.lab_vol, R.string.lab_vol_desc, Store.labVol) { if (it) warn = Labs.VOL else { Store.saveLab(Labs.VOL, false); Labs.restoreVolume(ctx, false) } }
        Text(stringResource(R.string.lab_vol_now, Labs.volText(ctx)), fontSize = 12.sp, color = p.sub)
        LabRow(Labs.DND, R.string.lab_dnd, R.string.lab_dnd_desc, Store.labDnd, enabled = Labs.dndSupported || Store.labDnd) {
            if (it) warn = Labs.DND else { Store.saveLab(Labs.DND, false); Labs.restoreDnd(ctx, false) }
        }
        if (!Labs.dndSupported) Text(stringResource(R.string.lab_dnd_unsupported), fontSize = 12.sp, color = p.sub)
        else if (Store.labDnd && !Labs.dndAccess(ctx)) {
            Text(stringResource(R.string.lab_dnd_need), fontSize = 12.sp, color = p.accent)
            NowButton(stringResource(R.string.lab_dnd_allow), primary = true) { openDndAccess(ctx) }
        }
        val left = Labs.pending(ctx)
        Text(if (left.isEmpty()) stringResource(R.string.lab_pending_none) else left.joinToString("\n"), fontSize = 12.sp, color = p.sub)
        NowButton(stringResource(R.string.lab_revert_all)) { revert = true }
    }

    warn?.let { k ->
        AlertDialog(onDismissRequest = { warn = null },
            title = { Text(stringResource(R.string.lab_sys_title)) },
            text = { Text(stringResource(if (k == Labs.VOL) R.string.lab_vol_warn else R.string.lab_dnd_warn), fontSize = 14.sp) },
            confirmButton = { TextButton({
                Store.saveLab(k, true); warn = null
                if (k == Labs.DND && !Labs.dndAccess(ctx)) openDndAccess(ctx)
            }) { Text(stringResource(R.string.lab_understood)) } },
            dismissButton = { TextButton({ warn = null }) { Text(stringResource(R.string.cancel)) } })
    }
    if (revert) AlertDialog(onDismissRequest = { revert = false },
        title = { Text(stringResource(R.string.lab_revert_all)) },
        text = { Text(stringResource(R.string.lab_revert_q)) },
        confirmButton = { TextButton({ Labs.revertAll(ctx); revert = false }) { Text(stringResource(R.string.lab_revert_all)) } },
        dismissButton = { TextButton({ revert = false }) { Text(stringResource(R.string.cancel)) } })
}

private fun openDndAccess(ctx: android.content.Context) {
    runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
