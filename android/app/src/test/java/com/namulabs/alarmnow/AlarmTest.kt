package com.namulabs.alarmnow

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** 이 폰 알람의 시각 셈 · 밖에서 온 글 · 업데이트 파일의 주소 */
class AlarmTest {
    private val was = TimeZone.getDefault()
    @After fun back() { TimeZone.setDefault(was); DaysOff.use("") }
    private fun f() = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
    private fun zone(z: String) = TimeZone.setDefault(TimeZone.getTimeZone(z))
    private fun next(a: PAlarm, from: String): String? = a.next(f().parse(from)!!.time)?.let { f().format(it) }

    @Test fun plain() {
        zone("Asia/Seoul"); val a = PAlarm(hour = 7, minute = 0, days = 31)
        assertEquals("2027-01-04 07:00", next(a, "2027-01-03 12:00")); assertEquals("2027-01-05 07:00", next(a, "2027-01-04 07:00")); assertEquals("2027-01-11 07:00", next(a, "2027-01-08 08:00"))
        assertEquals("2027-01-05 07:00", next(PAlarm(hour = 7), "2027-01-04 08:00")); assertNull(next(a.copy(on = false), "2027-01-04 08:00"))
    }
    @Test fun date() {
        zone("Asia/Seoul"); val a = PAlarm(hour = 9, minute = 30, date = "2027-02-28")
        assertEquals("2027-02-28 09:30", next(a, "2027-01-04 08:00")); assertNull(next(a, "2027-02-28 09:30")); assertNull(next(a.copy(date = "어느 날"), "2027-01-01 00:00"))
        val s = a.copy(snoozeAt = f().parse("2027-02-28 09:35")!!.time); assertEquals("2027-02-28 09:35", next(s, "2027-02-28 09:31"))
    }
    @Test fun daysOff() {
        zone("Asia/Seoul"); DaysOff.use("2027-01-05~2027-01-07,bad,2027-03-09~2027-03-01"); assertEquals(1, DaysOff.list.size)
        assertEquals("2027-01-08 07:00", next(PAlarm(hour = 7, days = 127), "2027-01-04 08:00")); assertEquals("2027-01-05 07:00", next(PAlarm(hour = 7), "2027-01-04 08:00")); assertEquals("2027-01-06 07:00", next(PAlarm(hour = 7, date = "2027-01-06"), "2027-01-04 08:00"))
    }
    @Test fun summerTime() {
        zone("America/New_York"); val a = PAlarm(hour = 2, minute = 30, days = 127)
        assertEquals("2027-03-14 03:30", next(a, "2027-03-13 12:00")); assertEquals("2027-03-15 02:30", next(a, "2027-03-14 04:00")); assertEquals("2027-11-07 01:30", next(PAlarm(hour = 1, minute = 30, days = 127), "2027-11-06 12:00"))
    }
    @Test fun savedOne() {
        val a = PAlarm.from(JSONObject("""{"id":"x","h":99,"m":-3,"days":999,"label":"회의","on":true,"chain":500}""")); assertEquals(23, a.hour); assertEquals(0, a.minute); assertEquals(103, a.days); assertEquals(60, a.chain)
        val b = PAlarm(hour = 6, minute = 5, days = 3, label = "가", date = "2027-01-02", chain = 3); assertEquals(b, PAlarm.from(JSONObject(b.toJson().toString())))
        val old = PAlarm.from(JSONObject("""{"id":"k","h":7,"m":5,"days":31,"label":"","on":true,"vib":true,"sound":"","share":true,"snooze":0}""")); assertEquals("", old.date); assertEquals(0, old.chain)
    }
    @Test fun strangers() {
        assertFalse(Safe.shallow("[".repeat(100000))); assertTrue(Safe.shallow("""{"a":"[[[["}""", 2)); assertThrows(Exception::class.java) { Safe.json("{\"a\":".repeat(5000)) }
        assertEquals("ab", Safe.clean("a\u202eb")); assertTrue(Safe.serverOk("https://ntfy.sh")); for (s in listOf("http://ntfy.sh", "https://a@b.c", "https://x/?a", "javascript:1", "https://", "https://a b")) assertFalse(s, Safe.serverOk(s)); assertFalse(Safe.topicOk("a/b"))
    }
    @Test fun updateAddress() {
        val ok = "https://github.com/kgy9948/WakeMesh/releases/download/v1.8.0/WakeMesh-1.8.0.apk"; assertTrue(Safe.ours(ok))
        for (u in listOf(null, ok.replace("https", "http"), ok.replace("kgy9948", "other"), ok.replace("WakeMesh/rel", "Other/rel"), "$ok?x", ok.replace("v1.8.0/", "../"), "https://github.com.evil.example/kgy9948/WakeMesh/releases/download/v1/a.apk")) assertFalse("$u", Safe.ours(u))
        assertNull(Safe.digest("sha256:12")); assertNull(Safe.digest(null)); assertEquals("a".repeat(64), Safe.digest("sha256:" + "A".repeat(64)))
    }
}
