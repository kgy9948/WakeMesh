package com.namulabs.alarmnow

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 잠금 화면 위에 뜨는 알람 화면: 큰 시각 · 이름 · 끄기 · 다시 알림. 다른 곳에서 꺼지면 저절로 닫힌다 */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        if (Store.labBright) window.attributes = window.attributes.apply { screenBrightness = 1f }   // 🧪 울릴 때 화면 밝기 최대 (이 화면에서만)
        setContent {
            val dark = when (Store.theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
            NowTheme(dark) { AlarmScreen { finish() } }
        }
    }
}

@Composable
private fun AlarmScreen(close: () -> Unit) {
    val p = LocalPal.current
    val r = Ringer.active
    LaunchedEffect(r) { if (r == null) close() }
    if (r == null) return
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(r.time, fontSize = 72.sp, fontWeight = FontWeight.Bold, color = p.accent)
        Spacer(Modifier.height(8.dp))
        Text(r.text, fontSize = if (r.more.isEmpty()) 26.sp else 20.sp, color = p.text, textAlign = TextAlign.Center)
        if (r.note.isNotEmpty()) Text(r.note, fontSize = 15.sp, color = p.accent, textAlign = TextAlign.Center)
        Text(androidx.compose.ui.res.stringResource(R.string.alarm_of, r.from), fontSize = 14.sp, color = p.sub)
        Spacer(Modifier.height(48.dp))
        // 🧪 불을 켜야 꺼지기: 밝기 센서가 방이 밝다고 할 때까지 '끄기' 를 막음. 1분이 지나면 그냥도 끌 수 있음 (센서 고장 · 정전)
        val dark = if (Store.labLight) rememberDark() else null
        if (dark == null) NowButton(tr("끄기", "Turn off"), primary = true, modifier = Modifier.fillMaxWidth().height(64.dp)) { Ringer.reply(ctx, "dismiss") }
        else Text(tr("불을 켜면 끌 수 있습니다 (지금 $dark lx, $LIGHT lx 부터)", "Turn on the light to switch this off (now $dark lx, needs $LIGHT lx)"), fontSize = 17.sp, color = p.text, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp))
        Spacer(Modifier.height(12.dp))
        NowButton(tr("${r.snooze}분 뒤 다시", "Again in ${r.snooze} min"), modifier = Modifier.fillMaxWidth().height(56.dp)) { Ringer.reply(ctx, "snooze") }
    }
}

/** 방이 밝아야 하는 정도 (보통 켠 방이 150 ~ 500 lx) */
private const val LIGHT = 80
/** 아직 어두우면 지금 밝기(lx), 끌 수 있으면 null. 밝기 센서가 없거나 1분이 지나면 늘 null */
@Composable
private fun rememberDark(): Int? {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var lx by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Int?>(0) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        val sm = ctx.getSystemService(android.hardware.SensorManager::class.java); val s = sm?.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT)
        val l = object : android.hardware.SensorEventListener { override fun onSensorChanged(e: android.hardware.SensorEvent) { if (lx != null) lx = e.values[0].toInt().takeIf { it < LIGHT } }; override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {} }
        if (s == null || !sm.registerListener(l, s, android.hardware.SensorManager.SENSOR_DELAY_NORMAL)) lx = null
        onDispose { runCatching { sm?.unregisterListener(l) } }
    }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(60_000); lx = null }
    return lx
}
