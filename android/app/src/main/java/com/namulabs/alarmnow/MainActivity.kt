package com.namulabs.alarmnow

import android.Manifest
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!Store.paired) Store.init(this)
        AfterUpdate.seen(this); UpdateCheck.cleanup(this)
        handleLink(intent)
        Store.checkSetup(this)
        // 처음 설정 마법사가 뜨면 거기서 설명과 함께 묻는다
        if (!Store.showSetup && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        ListenService.start(this)
        setContent {
            val sys = isSystemInDarkTheme()
            val dark = when (Store.theme) { "dark" -> true; "light" -> false; else -> sys }
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(0xE6FFFFFF.toInt(), 0x801B1B1B.toInt()) { dark })
                onDispose {}
            }
            NowTheme(dark) { if (Store.showSetup) SetupWizard(this) { Store.showSetup = false } else Screen(this); AskPair(this) }
        }
        NowBoot.play(this, savedInstanceState, when (Store.theme) { "dark" -> true; "light" -> false; else -> NowBoot.systemDark(this) })
        FreeDroidWarn.attach(this, savedInstanceState, { warnLook(this) }, ready = { !Store.showSetup && Ringer.active == null && !NowBoot.showing })
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); FreeDroidWarn.newIntent(this, intent); handleLink(intent) }

    private fun handleLink(i: Intent?) {
        val d = i?.data ?: return
        if (d.scheme == "alarmnow") pairWith(d.toString()); intent = Intent(intent).setData(null)
    }

    /** PC 의 연결 QR 찍기 (Google 코드 스캐너, 카메라 권한 없이) */
    fun scanQr() {
        val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, opts).startScan()
            .addOnSuccessListener { b -> b.rawValue?.let { pairWith(it) } }
            .addOnFailureListener { Toast.makeText(this, tr("QR 스캐너를 열지 못했습니다. '코드 붙여넣기'를 쓰세요.", "Could not open the QR scanner. Use 'Paste code'.") + " (${it.message})", Toast.LENGTH_LONG).show() }
    }

    /** PC 창의 '코드 복사'로 복사한 연결 코드 붙여넣기 */
    fun pasteCode() {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        if (clip.isNullOrBlank()) Toast.makeText(this, tr("클립보드가 비어 있습니다. PC 창에서 '코드 복사'를 누르세요.", "The clipboard is empty. Press 'Copy code' in the PC window."), Toast.LENGTH_LONG).show() else pairWith(clip)
    }

    /** 연결할지 물어보는 중인 코드. 웹 페이지의 링크 한 번으로 내 PC 대신 남의 것과 이어지지 않게 늘 물어봄 */
    var asking by mutableStateOf<String?>(null)
    fun pairWith(code: String) {
        if (Store.peek(code) == null) { Toast.makeText(this, tr("WakeMesh 연결 코드가 아닙니다", "This is not a WakeMesh link code"), Toast.LENGTH_LONG).show(); return }
        asking = code
    }
    fun pairNow(code: String) {
        if (Store.paired) Relay.send(JSONObject().put("t", "bye"))
        val err = Store.pair(code)
        if (err != null) { Toast.makeText(this, err, Toast.LENGTH_LONG).show(); return }
        Guardian.clear(this)
        Relay.send(JSONObject().put("t", "hello").put("name", Relay.deviceName).put("cap", 1))
        Toast.makeText(this, tr("${Store.pcName} 와 연결했습니다", "Linked with ${Store.pcName}"), Toast.LENGTH_SHORT).show()
        ListenService.stop(this); ListenService.start(this)
    }
}

@Composable
private fun AskPair(act: MainActivity) {
    val code = act.asking ?: return; val (pc, host) = Store.peek(code) ?: return
    AlertDialog(onDismissRequest = { act.asking = null }, title = { Text(tr("$pc 와 연결할까요?", "Link with $pc?")) },
        text = { Text(tr("내 PC 의 WakeMesh 창에서 본 코드일 때만 연결하세요. 연결한 PC 는 이 폰을 울릴 수 있습니다.", "Only continue if this code came from the WakeMesh window on your own PC. A linked PC can make this phone ring.") +
            (if (Store.paired) "\n\n" + tr("지금 연결된 ${Store.pcName} 와는 끊어집니다. 그 PC 의 알람은 더 이상 이 폰에서 울리지 않습니다.", "The link with ${Store.pcName} ends. Alarms of that PC will no longer ring here.") else "") + "\n\n" + tr("중계 서버", "Relay server") + ": $host") },
        confirmButton = { TextButton({ act.asking = null; act.pairNow(code) }) { Text(tr("연결", "Link")) } }, dismissButton = { TextButton({ act.asking = null }) { Text(stringResource(R.string.cancel)) } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Screen(act: MainActivity) {
    LaunchedEffect(Unit) { UpdateCheck.autoCheck(act) }
    val p = LocalPal.current
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("WakeMesh", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = p.text)
        Text(tr("PC 든 이 폰이든 한 곳에서 알람이 울리면, 연결된 모든 기기(PC · 폰 · 이어진 워치)가 같이 울립니다. 어디서 꺼도 전부 멈춥니다.", "When an alarm rings on the PC or on this phone, every linked device (PC, phones, paired watch) rings too. Turn it off anywhere and all of them stop."), fontSize = 14.sp, color = p.sub)

        UpdateCard(act)
        if (!Store.paired) {
            NowCard(tr("PC 연결", "Link a PC"), tr("PC 의 WakeMesh › 기기 › '새 기기 연결 (QR)' 을 누르고 그 QR 을 찍으세요.", "On the PC, open WakeMesh › Devices › 'Link a new device (QR)' and scan the code.")) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NowButton(tr("QR 찍기", "Scan QR"), primary = true) { act.scanQr() }
                    NowButton(tr("코드 붙여넣기", "Paste code")) { act.pasteCode() }
                }
            }
        } else {
            NowCard {
                Text(if (Store.connected) tr("연결됨 · 알람을 기다리는 중", "Linked · waiting for alarms") else Store.status.ifEmpty { tr("연결 준비 중", "Preparing the link") }, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = p.text)
                Text("PC: ${Store.pcName}", fontSize = 14.sp, color = p.sub)
                if (Store.last.isNotEmpty()) Text(tr("마지막 알람: ${Store.last}", "Last alarm: ${Store.last}"), fontSize = 13.sp, color = p.sub)
                PcNextLine()
                if (Guardian.items.isNotEmpty() && Store.ringHere) Text(tr("PC 알람 ${Guardian.items.size}개를 함께 지키는 중: PC 가 꺼져 있으면 이 폰이 대신 울립니다", "Keeping watch over ${Guardian.items.size} PC alarms: if the PC is off, this phone rings instead"), fontSize = 13.sp, color = p.sub)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NowButton(tr("이 폰에서 시험 울림", "Test on this phone")) { Ringer.start(ctx, "local-test", tr("시험 울림", "Test"), java.text.SimpleDateFormat("HH:mm").format(java.util.Date()), 60, 5) }
                    NowButton(tr("다른 기기 울려 보기", "Test the other devices")) {
                        Relay.send(JSONObject().put("t", "ring").put("id", "ph-test" + System.currentTimeMillis().toString(36)).put("label", tr("시험 울림 (${Relay.deviceName})", "Test (${Relay.deviceName})"))
                            .put("time", java.text.SimpleDateFormat("HH:mm").format(java.util.Date())).put("dev", Relay.deviceName))
                        Toast.makeText(ctx, tr("PC 와 다른 기기에서 울립니다. 거기서 끄세요.", "The PC and other devices ring. Turn it off there."), Toast.LENGTH_SHORT).show()
                    }
                    NowButton(tr("연결 끊기", "Unlink")) {
                        Relay.send(JSONObject().put("t", "bye"))
                        Store.unpair(); Guardian.clear(ctx); ListenService.stop(ctx)
                    }
                }
            }
        }

        Permissions()

        PhoneAlarmsCard()
        DaysOffCard()
        HistoryCard()

        if (Store.paired) ShareCard()

        NowCard(tr("설정", "Settings")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("진동", "Vibrate"), Modifier.weight(1f), color = p.text)
                Switch(Store.vibrate, { Store.saveVibrate(it) })
            }
            Text(tr("화면", "Display"), color = p.text)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("system" to tr("시스템 따라가기", "System"), "light" to tr("심플 라이트", "Simple light"), "dark" to tr("심플 다크", "Simple dark")).forEach { (k, l) ->
                    FilterChip(Store.theme == k, { Store.saveTheme(k) }, label = { Text(l) })
                }
            }
            val bootCtx = androidx.compose.ui.platform.LocalContext.current
            var boot by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(NowBoot.wanted(bootCtx)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(androidx.compose.ui.res.stringResource(R.string.boot_anim), Modifier.weight(1f), color = p.text)
                Switch(boot, { boot = it; NowBoot.setWanted(bootCtx, it) })
            }
            SoundSettings()
            Text(tr("알람은 휴대폰의 알람 음량으로 울립니다 (무음 모드에서도 울림).", "Alarms use the phone's alarm volume, also in silent mode."), fontSize = 13.sp, color = p.sub)
            NowButton(androidx.compose.ui.res.stringResource(R.string.setup_again)) { Store.showSetup = true }
        }
        LabsCard()
        UpdateSettings(act)
        NowCard(tr("문의 · 후원", "Contact · support")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NowButton(tr("이메일", "Email")) { open(ctx, "mailto:kgy9948@naver.com?subject=" + Uri.encode("[WakeMesh Android] 문의")) }
                NowButton("X") { open(ctx, "https://x.com/daenamu_Labs") }
                NowButton(tr("후원", "Support")) { open(ctx, "https://kgy9948.github.io/#support") }
            }
            NowButton(tr("'Android 개발자 확인' 안내 다시 보기", "Show the Android developer verification notice again")) { FreeDroidWarn.again(ctx) { warnLook(ctx) } }
            Text(FreeDroidWarn.creditText(), fontSize = 12.sp, color = p.sub)
            Text(tr("NAMU.LABS · MIT 라이선스 · 메시지는 기기마다 다른 키로 암호화되어 중계 서버(ntfy)를 거칩니다.", "NAMU.LABS · MIT licence · messages pass the relay (ntfy) encrypted with a separate key for each device."), fontSize = 12.sp, color = p.sub)
        }
    }
}

/** 함께 울리기: 다른 기기 알람을 여기서 울릴지 · 이 폰 알람을 다른 기기에 알릴지 */
@Composable
fun ShareCard() {
    val p = LocalPal.current
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2000); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick
    val access = AlarmWatch.allowed(ctx)
    NowCard(tr("함께 울리기", "Ring together")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("다른 기기(PC 등)의 알람을 이 폰에서도 울리기", "Ring here for alarms of other devices (PC etc.)"), Modifier.weight(1f), color = p.text)
            Switch(Store.ringHere, { Store.saveRingHere(it) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("이 폰 알람을 다른 기기에도 알리기", "Tell other devices about alarms of this phone"), Modifier.weight(1f), color = p.text)
            Switch(Store.share, { Store.saveShare(it) })
        }
        if (Store.share && !access) {
            Text(tr("이 폰 시계 앱의 알람이 울리는 것을 알아채려면 '알림 접근'을 허용해야 합니다. 알람 알림만 보고, 다른 알림 내용은 보내지 않습니다.", "To notice when the clock app rings, 'notification access' is needed. Only alarm notifications are looked at; nothing else is sent."), fontSize = 13.sp, color = p.sub)
            NowButton(tr("알림 접근 허용", "Allow notification access"), primary = true) {
                val i = if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, AlarmWatch.component(ctx).flattenToString())
                        else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            }
        } else if (Store.share) Text(tr("시계 앱 알람이 울리면 PC 와 다른 기기도 같이 울립니다. 어디서 끄면 이 폰의 알람도 꺼집니다.", "When the clock app rings, the PC and other devices ring too. Turn it off anywhere and it stops here as well."), fontSize = 13.sp, color = p.sub)
        Text(tr("PC 에서도 기기마다 '이 기기에서 울리기'를 끌 수 있습니다.", "You can also switch off ringing for a single device on the PC."), fontSize = 12.sp, color = p.sub)
    }
}

private fun open(ctx: android.content.Context, url: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }

/** 알람이 제대로 울리는 데 필요한 허용들 (알림 · 잠금 화면 전체 화면 · 배터리 최적화 제외) */
@Composable
private fun Permissions() {
    val p = LocalPal.current
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2000); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick
    val nm = ctx.getSystemService(NotificationManager::class.java)
    val notif = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val full = Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()
    val battery = (ctx.getSystemService(android.content.Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)
    if (notif && full && battery) return
    NowCard(tr("허용이 필요합니다", "Permissions needed"), tr("알람을 놓치지 않으려면 아래를 허용해 주세요.", "Please allow these so no alarm is missed.")) {
        if (!notif) NowButton(tr("알림 허용", "Allow notifications")) { runCatching { ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        if (!full) NowButton(tr("잠금 화면 위 전체 화면 알람 허용", "Allow full-screen alarms on the lock screen")) {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        if (!battery) NowButton(tr("배터리 최적화에서 빼기 (연결 유지)", "Exclude from battery optimisation (keeps the link)")) {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        Text(tr("워치: 폰과 이어진 워치 앱(Galaxy Wearable · Wear OS)에서 WakeMesh 알림을 켜 두면 워치도 진동하고 버튼으로 끌 수 있습니다.", "Watch: turn on WakeMesh notifications in the watch app (Galaxy Wearable, Wear OS) and the watch vibrates too and can turn the alarm off."), fontSize = 12.sp, color = p.sub)
    }
}
