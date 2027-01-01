// 시각 셈 시험: 서머타임 · 시간대 바뀜 · 시계 고침 · 절전 · 앱이 꺼져 있던 동안 · 쉬는 날 · 저장 (창 · 소리 · 인터넷 없음)
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using AlarmNow;
using NowKit;

static class Unit
{
    static int ok, bad; static DateTime now; static List<string> log = new List<string>();
    static void Is(string what, object got, object want) { if (Equals(got?.ToString(), want?.ToString())) ok++; else { bad++; Console.WriteLine("FAIL " + what + "\n  got  " + got + "\n  want " + want); } }
    static DateTime U(string s) => DateTime.SpecifyKind(DateTime.Parse(s), DateTimeKind.Utc);
    static string Log() { var s = string.Join(" | ", log); log.Clear(); return s; }
    static void Set(string zone, string local, params Alarm[] l) { Clock.Zone = TimeZoneInfo.FindSystemTimeZoneById(zone); now = Clock.Utc(DateTime.Parse(local)); Kit.Set("alive", null); Alarms.All = l.ToList(); Alarms.Start(); log.Clear(); }
    static void Run(int seconds, int step = 1) { for (int i = 0; i < seconds; i += step) { now = now.AddSeconds(step); Alarms.Tick(); } }
    static Alarm A(int h, int m, int days = 127) => new Alarm { Hour = h, Minute = m, Days = days, Label = h + ":" + m };
    static int Main()
    {
        Console.OutputEncoding = Encoding.UTF8; File.WriteAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "portable.txt"), ""); string data = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "data"); if (Directory.Exists(data)) Directory.Delete(data, true);
        Kit.Meta = new AppMeta { Name = "WakeMesh", Repo = "kgy9948/WakeMesh" }; I18n.Init("ko"); Is("test folder only", Kit.DataDir.StartsWith(AppDomain.CurrentDomain.BaseDirectory, StringComparison.OrdinalIgnoreCase), true); if (bad > 0) return 1;
        Clock.Utc_ = () => now; Alarms.Due += a => log.Add("ring " + a.Label + " @" + Clock.Local(now).ToString("MM-dd HH:mm:ss")); Alarms.Missed += l => log.Add("missed " + string.Join(",", l.Select(x => x.a.Label + " " + x.at.ToString("MM-dd HH:mm"))));
        const string NY = "Eastern Standard Time", KR = "Korea Standard Time", UK = "GMT Standard Time";

        Set(KR, "2027-01-04 06:59:57", A(7, 0)); Run(6); Is("plain", Log(), "ring 7:0 @01-04 07:00:00"); Run(86400, 20); Is("next day", Log(), "ring 7:0 @01-05 07:00:03");
        Set(NY, "2027-03-14 01:59:50", A(2, 30), A(3, 0), A(1, 59)); Run(7200); Is("spring: a time that does not exist rings when the clock jumps", Log(), "ring 2:30 @03-14 03:00:00 | ring 3:0 @03-14 03:00:00");
        Set(NY, "2027-11-07 00:59:50", A(1, 30)); Run(3 * 3600); Is("autumn: a time that comes twice rings once", Log(), "ring 1:30 @11-07 01:30:00");
        Set(NY, "2027-03-14 01:59:58", A(2, 30)); now = now.AddMinutes(5); Alarms.Tick(); Is("spring, 5 minutes asleep", Log(), "ring 2:30 @03-14 03:04:58");
        var t10 = A(7, 0); Set(KR, "2027-01-04 06:30:00", t10); var q = Alarms.In(3600, "타이머"); Alarms.All.Add(q); Run(600); Clock.Zone = TimeZoneInfo.FindSystemTimeZoneById(UK); Is("moved to London: 7:00 there", Alarms.Upcoming(Clock.Now).Value.alarm.Label, "타이머"); Run(3000); Is("timer keeps its length", Log(), "ring 타이머 @01-03 22:30:00"); Run(9 * 3600, 5); Is("7:00 in London", Log(), "ring 7:0 @01-04 07:00:00");
        Set(KR, "2027-01-04 06:55:00", A(7, 0)); now = now.AddMinutes(12); Alarms.Tick(); Is("12 minutes asleep, 7 late", Log(), "ring 7:0 @01-04 07:07:00");
        Set(KR, "2027-01-04 06:55:00", A(7, 0), A(7, 3), A(8, 0)); now = now.AddMinutes(40); Alarms.Tick(); Is("40 minutes asleep", Log(), "missed 7:0 01-04 07:00,7:3 01-04 07:03"); Run(1600); Is("the next one still rings", Log(), "ring 8:0 @01-04 08:00:00");
        var once = new Alarm { Hour = 7, Minute = 0, Label = "한 번" }; Set(KR, "2027-01-04 06:55:00", once); now = now.AddHours(3); Alarms.Tick(); Is("one-time alarm missed", Log() + " " + once.Enabled, "missed 한 번 01-04 07:00 False"); Run(86400 * 2, 30); Is("does not ring a day later by surprise", Log(), "");
        // 꺼져 있던 동안
        var w = A(7, 0, 31); Set(KR, "2027-01-04 06:00:00", w); Run(10); Alarms.Stop(); now = now.AddHours(30); Alarms.Start(); Alarms.Tick(); Is("app was off", Log(), "missed 7:0 01-04 07:00,7:0 01-05 07:00"); Alarms.Stop(); now = Clock.Utc(DateTime.Parse("2027-01-06 07:04:00")); Alarms.Start(); Alarms.Tick(); Is("back 4 minutes late", Log(), "ring 7:0 @01-06 07:04:00"); Alarms.Stop(); now = now.AddSeconds(30); Alarms.Start(); Alarms.Tick(); Is("restart does not ring again", Log(), "");
        Set(KR, "2027-01-04 06:59:58", A(7, 0)); Run(5); Log(); now = now.AddMinutes(-4); Alarms.Tick(); Run(600); Is("clock set back: not twice", Log(), "");
        Set(KR, "2030-01-04 06:59:58", A(7, 0)); Run(5); Log(); now = Clock.Utc(DateTime.Parse("2027-01-04 06:00:00")); Alarms.Tick(); Run(7200, 5); Is("clock was years ahead: rings again after it is corrected", Log(), "ring 7:0 @01-04 07:00:00");
        Set(KR, "2027-01-04 06:50:00", A(7, 0)); now = now.AddYears(1); Alarms.Tick(); Is("clock jumped a year", Log().StartsWith("missed 7:0"), true); now = now.AddYears(-1); Alarms.Tick(); Run(900); Is("and came back", Log(), "ring 7:0 @01-04 07:00:00");
        // 다시 알림 · 건너뛰기 · 쉬는 날 · 날짜
        var x1 = A(7, 0); x1.Label = ""; var x2 = A(7, 1); x2.Label = ""; Set(KR, "2027-01-04 07:02:00", x1, x2); Alarms.Snooze(x1, 5); Alarms.Snooze(x2, 6); Is("two alarms without a name keep both snoozes", Alarms.All.Count(a => a.Temp), 2); Alarms.Snooze(Alarms.All.First(a => a.Temp), 5); Is("snoozed again: replaced", Alarms.All.Count(a => a.Temp), 2);
        var d = A(7, 0, 31); Set(KR, "2027-01-04 08:00:00", d); DaysOff.Add(DateTime.Parse("2027-01-05"), DateTime.Parse("2027-01-07")); Is("days off", d.Next(Clock.Now).Value.ToString("MM-dd HH:mm"), "01-08 07:00"); d.SkipNext(true); Is("and skipped once", d.Next(Clock.Now).Value.ToString("MM-dd HH:mm"), "01-11 07:00"); d.SkipNext(false); Run(4 * 86400, 7); Is("silent on days off, then back", Log().Substring(0, 20), "ring 7:0 @01-08 07:0");
        var o = new Alarm { Hour = 7, Minute = 0, Label = "치과", Date = "2027-01-06" }; Set(KR, "2027-01-04 08:00:00", o); Run(5 * 86400, 7); Is("date, also on a day off", Log().Substring(0, 19), "ring 치과 @01-06 07:0"); Is("date passed", o.Next(Clock.Now), null); DaysOff.Remove(DateTime.Parse("2027-01-05"), DateTime.Parse("2027-01-07")); Kit.Set("daysoff", "x~y,2027-02-31~2027-03-01,,2027-03-05~2027-03-01"); Is("broken days off ignored", DaysOff.List.Count, 0); Kit.Set("daysoff", null);
        Set(KR, "2027-06-10 12:00:00"); foreach (var (s, r) in new[] { ("1/15", "2028-01-15"), ("6/10", "2027-06-10"), ("12월 3일", "2027-12-03"), ("2027-07-01", "2027-07-01"), ("2/29", "2028-02-29"), ("2027-02-29", null), ("13/1", null), ("0/5", null), ("내일", null), ("", null) }) Is("day " + s, Alarm.ParseDay(s), r);
        // 아무 시간대 · 아무 알람: 1분씩 세어 본 것과 같은지
        var rnd = new Random(7); int wrong = 0; foreach (var z in new[] { NY, UK, KR, "Lord Howe Standard Time", "Chatham Islands Standard Time", "Nepal Standard Time" }) { Clock.Zone = TimeZoneInfo.FindSystemTimeZoneById(z); for (int i = 0; i < 300; i++) { var a = A(rnd.Next(24), rnd.Next(60), rnd.Next(1, 128)); var from = U("2027-01-01").AddMinutes(rnd.Next(525600)); var got = a.NextUtc(from); var m = new DateTime(from.Ticks - from.Ticks % TimeSpan.TicksPerMinute, DateTimeKind.Utc); DateTime? want = null; var prev = Clock.Local(m); for (int k = 1; k < 8 * 1440 + 200; k++) { var l = Clock.Local(m.AddMinutes(k)); for (var v = l > prev && (l - prev).TotalMinutes > 1 ? prev.AddMinutes(1) : l; v <= l; v = v.AddMinutes(1)) if (v.Hour == a.Hour && v.Minute == a.Minute && (a.Days >> (((int)v.DayOfWeek + 6) % 7) & 1) == 1) { want = m.AddMinutes(k); break; } prev = l; if (want != null) break; } if (got != want && !(want != null && Clock.Zone.IsAmbiguousTime(Clock.Local(want.Value)))) { wrong++; if (wrong < 4) Console.WriteLine(z + " " + a.Label + " from " + from + " got " + got + " want " + want); } } } Is("1800 random alarms in 6 time zones", wrong, 0);

        // ── 저장 ──
        Set(KR, "2027-01-04 08:00:00", A(7, 0), A(8, 30)); Alarms.Save(); string f = Path.Combine(Kit.DataDir, "alarms.json"); Alarms.All[0].Label = "고침"; Alarms.Save(); File.WriteAllText(f, "[{\"id\":"); Alarms.All = new List<Alarm>(); Alarms.Load(); Is("broken file: the one before", Alarms.All.Count, 2); Is("broken one kept", File.Exists(f + ".broken"), true); Alarms.Save(); Is("saved again", MiniJson.Arr(MiniJson.Parse(File.ReadAllText(f))).Count, 2);
        File.WriteAllText(f, new string('[', 100000)); File.Delete(f + ".bak"); int n0 = Alarms.All.Count; Alarms.Load(); Is("unreadable: what is in memory stays", Alarms.All.Count, n0);
        Alarms.Save(); System.Threading.Thread.Sleep(30); var other = MiniJson.Arr(MiniJson.Parse(File.ReadAllText(f))); other.Add(A(9, 9).ToJson()); File.WriteAllText(f, MiniJson.Write(other)); Alarms.All.Add(A(5, 5)); Alarms.Save(); Is("added by the command line in the same second", string.Join(" ", Alarms.All.Select(a => a.Hour).OrderBy(h => h)), "5 7 8 9"); var gone = Alarms.All.First(a => a.Hour == 9); System.Threading.Thread.Sleep(30); File.SetLastWriteTimeUtc(f, DateTime.UtcNow.AddSeconds(5)); Alarms.Remove(gone); Alarms.Save(); Is("a removed one does not come back", Alarms.All.Count, 3);
        using (new FileStream(f + ".tmp", FileMode.Create, FileAccess.Write, FileShare.None)) { Alarms.Save(); Is("cannot save: told", Alarms.SaveFailed, true); } Alarms.Save(); Is("saved later", Alarms.SaveFailed, false);
        var odd = Alarm.FromJson(MiniJson.Parse("{\"h\":99,\"m\":-5,\"days\":9999,\"chain\":1e9,\"at\":\"zzz\"}")); Is("odd numbers", odd.Hour + ":" + odd.Minute + " " + odd.Days + " " + odd.Chain + " " + odd.At, "23:0 127 60 ");
        var old = Alarm.FromJson(MiniJson.Parse("{\"id\":\"a\",\"h\":7,\"m\":5,\"days\":0,\"label\":\"x\",\"on\":true,\"targets\":\"\",\"fired\":\"\",\"at\":\"2027-01-04T07:05:09.0000000+09:00\",\"temp\":true,\"skip\":\"\"}")); Is("timer of 1.7.1", old.AtUtc.Value.ToString("o"), "2027-01-03T22:05:09.0000000Z");
        // ── 암호 · 밖에서 온 글 ──
        var key = Enumerable.Range(0, 32).Select(i => (byte)i).ToArray(); string sealed_ = Link.Seal("{\"t\":\"ring\"}", key); Is("seal", Link.Open(sealed_, key), "{\"t\":\"ring\"}"); Is("changed by one letter", Link.Open(sealed_.Substring(0, 30) + (sealed_[30] == 'A' ? 'B' : 'A') + sealed_.Substring(31), key), null); Is("clip", Link.Clip("a\r\nb\u0007" + new string('x', 300), 10), "a  b xxxxx");
        for (int i = 0; i < 500; i++) History.Add("off", "07:00", "x", "PC", i); History.Add("missed", "07:00", "놓침", "", 0); Is("history has an end", History.All.Count, 400); Is("unseen", History.Unseen.Count, 1); History.MarkSeen(); Is("seen", History.Unseen.Count, 0);
        Console.WriteLine(ok + " ok, " + bad + " failed"); return bad > 0 ? 1 : 0;
    }
}
