// 알람 목록 · 저장 · 시계 (1초마다 다음 알람을 확인)
using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;
using NowKit;

namespace AlarmNow
{
    public sealed class Alarm
    {
        public string Id = Guid.NewGuid().ToString("N").Substring(0, 10);
        public int Hour = 7, Minute = 0;
        /// <summary>요일 비트 (1 = 월 … 64 = 일). 0 = 한 번만</summary>
        public int Days;
        public string Label = "";
        public bool Enabled = true;
        /// <summary>울릴 곳: "" = 설정의 기본 · "all" = 전부 · "pc" = 이 PC 만 · 그 밖 = 기기 id 들 (쉼표, "pc" 포함 가능)</summary>
        public string Targets = "";
        /// <summary>마지막으로 울린(또는 놓쳤다고 알린) 회차 'yyyy-MM-dd HH:mm' (시계를 되돌려도 같은 회차는 다시 울리지 않게)</summary>
        public string FiredOn = "";
        /// <summary>빠른 알람(타이머) · 다시 알림: 이 순간에 한 번 (초까지). 있으면 Hour · Minute · Days 대신 씀. UTC 로 지켜서 시간대가 바뀌어도 '10분 뒤' 는 10분 뒤</summary>
        public DateTime? AtUtc;
        public DateTime? At { get => AtUtc == null ? (DateTime?)null : Clock.Local(AtUtc.Value); set => AtUtc = value == null ? (DateTime?)null : Clock.Utc(value.Value); }
        /// <summary>한 번 알람을 울릴 날짜 (yyyy-MM-dd). 비었으면 다음에 그 시각이 될 때</summary>
        public string Date = "";
        /// <summary>이 알람만의 소리 파일 ("" = 설정의 소리)</summary>
        public string SoundPath = "";
        /// <summary>늦잠 사슬: 이 분 동안 아무도 끄지 않으면 연결된 모든 기기와 이 PC 에서 크게 (0 = 쓰지 않음)</summary>
        public int Chain;
        /// <summary>지금 울리는 회차의 순간 (UTC, 저장하지 않음)</summary>
        public DateTime HitUtc;
        /// <summary>다시 알림이면 원래 알람의 id</summary>
        public string SnoozeOf = "";
        /// <summary>울리고 나면 목록에서 지움 (빠른 알람 · 다시 알림)</summary>
        public bool Temp;
        /// <summary>'다음 한 번 건너뛰기': 이 회차(yyyy-MM-dd HH:mm)는 울리지 않음</summary>
        public string Skip = "";

        public static string Key(DateTime at) => at.ToString("yyyy-MM-dd HH:mm", CultureInfo.InvariantCulture);

        public string TimeText => Hour.ToString("00") + ":" + Minute.ToString("00");
        static readonly string[] DayKo = { "월", "화", "수", "목", "금", "토", "일" };
        static readonly string[] DayEn = { "Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun" };
        public string DaysText
        {
            get
            {
                if (Days == 0) return Date.Length > 0 && DateTime.TryParseExact(Date, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var on) ? I18n.F("{0} 에 한 번", on.ToString(on.Year == Clock.Now.Year ? "M/d" : "yyyy/M/d", CultureInfo.InvariantCulture)) : I18n.T("한 번");
                if (Days == 127) return I18n.T("매일");
                if (Days == 31) return I18n.T("평일");
                if (Days == 96) return I18n.T("주말");
                var d = I18n.En ? DayEn : DayKo;
                return string.Join(" ", Enumerable.Range(0, 7).Where(i => (Days & (1 << i)) != 0).Select(i => d[i]));
            }
        }
        static int Bit(DayOfWeek w) => 1 << (((int)w + 6) % 7);   // 월 = 0

        /// <summary>from(이 PC 의 시각) 이후 처음 울릴 시각 (없으면 null)</summary>
        public DateTime? Next(DateTime from) => NextUtc(Clock.Utc(from)) is DateTime u ? Clock.Local(u) : (DateTime?)null;

        /// <summary>fromUtc 뒤 처음 울릴 순간 (UTC). 서머타임으로 없어진 시각이면 시계가 건너뛴 그 순간, 두 번 있는 시각이면 첫 번째</summary>
        public DateTime? NextUtc(DateTime fromUtc)
        {
            if (!Enabled) return null;
            if (AtUtc != null) return AtUtc.Value > fromUtc ? AtUtc : null;
            var first = Clock.Local(fromUtc).Date.AddDays(-1);
            if (Days == 0 && Date.Length > 0)
            {
                if (!DateTime.TryParseExact(Date, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var on)) return null;
                var one = Clock.Utc(on.AddHours(Hour).AddMinutes(Minute)); return one > fromUtc ? one : (DateTime?)null;
            }
            for (int i = 0; i < 420; i++)   // 쉬는 날이 길거나 건너뛴 회차가 있어도 그다음까지
            {
                var day = first.AddDays(i);
                if (Days != 0 && ((Days & Bit(day.DayOfWeek)) == 0 || DaysOff.Has(day))) continue;
                var at = day.AddHours(Hour).AddMinutes(Minute);
                if (Days != 0 && Skip.Length > 0 && Key(at) == Skip) continue;
                var utc = Clock.Utc(at);
                if (utc > fromUtc) return utc;
            }
            return null;
        }

        public Dictionary<string, object> ToJson() => new Dictionary<string, object>
        {
            ["id"] = Id, ["h"] = (double)Hour, ["m"] = (double)Minute, ["days"] = (double)Days, ["label"] = Label,
            ["on"] = Enabled, ["targets"] = Targets, ["fired"] = FiredOn,
            ["at"] = AtUtc == null ? "" : AtUtc.Value.ToString("o"), ["temp"] = Temp, ["skip"] = Skip,
            ["date"] = Date, ["sound"] = SoundPath, ["chain"] = (double)Chain, ["of"] = SnoozeOf
        };
        public static Alarm FromJson(object o) => new Alarm
        {
            Id = MiniJson.Str(o, "id") ?? Guid.NewGuid().ToString("N").Substring(0, 10),
            Hour = Num(o, 7, 0, 23, "h"), Minute = Num(o, 0, 0, 59, "m"), Days = Num(o, 0, 0, 127, "days"),
            Label = MiniJson.Str(o, "label") ?? "", Enabled = !(MiniJson.Get(o, "on") is bool b) || b,
            Targets = MiniJson.Str(o, "targets") ?? "", FiredOn = MiniJson.Str(o, "fired") ?? "",
            AtUtc = DateTimeOffset.TryParse(MiniJson.Str(o, "at") ?? "", CultureInfo.InvariantCulture, DateTimeStyles.AssumeLocal, out var at) ? at.UtcDateTime : (DateTime?)null,
            Temp = MiniJson.Get(o, "temp") is bool tp && tp, Skip = MiniJson.Str(o, "skip") ?? "",
            Date = MiniJson.Str(o, "date") ?? "", SoundPath = MiniJson.Str(o, "sound") ?? "", Chain = Num(o, 0, 0, 60, "chain"), SnoozeOf = MiniJson.Str(o, "of") ?? ""
        };
        static int Num(object o, int def, int min, int max, string k) { double d = MiniJson.Num(o, def, k); return double.IsNaN(d) ? def : (int)Math.Max(min, Math.Min(max, d)); }

        /// <summary>사람이 적은 날짜 → yyyy-MM-dd. '1/15' · '1월 15일' · '2027-01-15'. 해를 안 적었고 이미 지난 날이면 다음 해. 못 읽으면 null</summary>
        public static string ParseDay(string s)
        {
            var m = System.Text.RegularExpressions.Regex.Match((s ?? "").Trim(), @"^(?:(\d{4})\s*[-/.년]\s*)?(\d{1,2})\s*[-/.월]\s*(\d{1,2})\s*일?\.?$"); if (!m.Success) return null;
            int mo = int.Parse(m.Groups[2].Value), d = int.Parse(m.Groups[3].Value), y = m.Groups[1].Success ? int.Parse(m.Groups[1].Value) : Clock.Now.Year; if (mo < 1 || mo > 12 || y < 2000 || y > 2200) return null;
            for (int i = 0; i < 8; i++, y++) { if (d < 1 || d > DateTime.DaysInMonth(y, mo)) { if (m.Groups[1].Success || d < 1 || d > 31) return null; continue; } var on = new DateTime(y, mo, d); if (m.Groups[1].Success || on >= Clock.Now.Date) return on.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture); }
            return null;
        }
        /// <summary>반복 알람의 다음 회차를 건너뛰거나(true) 되돌림(false). 한 번 알람은 끄기/켜기</summary>
        public void SkipNext(bool skip)
        {
            if (skip) Kit.Set("skip.last", Id);   // '마지막에 건너뛴 알람 되돌리기' 에 씀
            if (Days == 0 || At != null) { Enabled = !skip; if (!skip) FiredOn = ""; return; }
            if (!skip) { Skip = ""; return; }
            Skip = "";
            var n = NextUtc(Clock.UtcNow);
            if (n != null) Skip = Key(Clock.Local(n.Value));
        }
        /// <summary>건너뛰기로 한 회차 (지났으면 null)</summary>
        public DateTime? Skipped => Skip.Length > 0 && DateTime.TryParseExact(Skip, "yyyy-MM-dd HH:mm", CultureInfo.InvariantCulture, DateTimeStyles.None, out var d) && d > Clock.Now ? d : (DateTime?)null;
    }

    /// <summary>시계 하나로: 시간대 · 서머타임을 아는 UTC ↔ 이 PC 의 시각. (시험에서는 시각과 시간대를 바꿔 끼움)</summary>
    public static class Clock
    {
        public static Func<DateTime> Utc_ = () => DateTime.UtcNow; static TimeZoneInfo _zone; static int _seen;
        public static DateTime UtcNow => Utc_();
        public static DateTime Now => Local(UtcNow);
        public static TimeZoneInfo Zone
        {
            get
            {
                if (_zone != null) return _zone;
                // .NET 은 시간대를 한 번 읽고 계속 씀 → 여행 등으로 시간대가 바뀌면 알람이 옛 시각에 울림. 가끔 다시 읽음
                int t = Environment.TickCount; if (t - _seen > 20000 || t < _seen) { _seen = t; TimeZoneInfo.ClearCachedData(); }
                return TimeZoneInfo.Local;
            }
            set => _zone = value;
        }
        public static DateTime Local(DateTime utc) => TimeZoneInfo.ConvertTimeFromUtc(DateTime.SpecifyKind(utc, DateTimeKind.Utc), Zone);
        public static DateTime Utc(DateTime local)
        {
            if (local.Kind == DateTimeKind.Utc) return local;
            var z = Zone; var d = DateTime.SpecifyKind(local, DateTimeKind.Unspecified);
            for (int i = 0; z.IsInvalidTime(d) && i < 240; i++) d = new DateTime(d.Year, d.Month, d.Day, d.Hour, d.Minute, 0).AddMinutes(1);      // 없어진 시각 → 시계가 건너뛴 순간
            if (z.IsAmbiguousTime(d)) return DateTime.SpecifyKind(d - z.GetAmbiguousTimeOffsets(d).Max(), DateTimeKind.Utc);      // 두 번 있는 시각 → 첫 번째
            return TimeZoneInfo.ConvertTimeToUtc(d, z);
        }
    }

    /// <summary>쉬는 날: 이 기간에는 반복 알람이 울리지 않음 (한 번 알람 · 빠른 알람은 그대로)</summary>
    public static class DaysOff
    {
        static string _raw; static List<(DateTime a, DateTime b)> _l = new List<(DateTime, DateTime)>();
        public static List<(DateTime a, DateTime b)> List
        {
            get
            {
                string raw = Kit.Get("daysoff", ""); if (raw == _raw) return _l; _raw = raw;
                return _l = raw.Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries).Select(x => x.Split('~')).Where(x => x.Length == 2).Select(x => (Day(x[0]), Day(x[1]))).Where(x => x.Item1 != null && x.Item2 != null && x.Item2 >= x.Item1).Select(x => (x.Item1.Value, x.Item2.Value)).OrderBy(x => x.Item1).Take(200).ToList();
            }
        }
        public static DateTime? Day(string s) => DateTime.TryParseExact((s ?? "").Trim(), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var d) ? d : (DateTime?)null;
        public static bool Has(DateTime day) { foreach (var (a, b) in List) if (day.Date >= a && day.Date <= b) return true; return false; }
        static void Save(IEnumerable<(DateTime a, DateTime b)> l) => Kit.Set("daysoff", string.Join(",", l.Select(x => Text(x.a) + "~" + Text(x.b))));
        static string Text(DateTime d) => d.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        public static void Add(DateTime a, DateTime b) { if (b < a) { var x = a; a = b; b = x; } var old = Clock.Now.Date.AddDays(-30); Save(List.Where(x => x.b >= old && !(x.a == a && x.b == b)).Concat(new[] { (a, b) })); Link.MarkNextDirty(); }
        public static void Remove(DateTime a, DateTime b) { Save(List.Where(x => !(x.a == a && x.b == b))); Link.MarkNextDirty(); }
    }

    public static class Alarms
    {
        public static List<Alarm> All = new List<Alarm>();
        const string FileName = "alarms.json";
        public static event Action Changed;
        static DateTime _stamp; static readonly HashSet<string> _gone = new HashSet<string>();
        static DateTime Stamp() { try { var f = Keep.PathOf(FileName); return File.Exists(f) ? File.GetLastWriteTimeUtc(f) : default; } catch { return default; } }
        /// <summary>다른 프로그램(명령줄)이 목록을 바꿨는지</summary>
        public static bool ChangedOutside => Stamp() != _stamp;

        static List<Alarm> ReadFile() => Keep.Read(FileName)?.Where(o => MiniJson.Obj(o) != null).Select(Alarm.FromJson).ToList();
        public static void Load()
        {
            _stamp = Stamp();
            var l = ReadFile(); if (l != null) All = l;      // 못 읽었으면 지금 목록을 그대로 둠
            All.RemoveAll(a => a.Temp && !a.Enabled && a.AtUtc != null && a.AtUtc < Clock.UtcNow.AddHours(-12));   // 지난 빠른 알람 · 다시 알림 정리
        }
        public static void Remove(Alarm a) { All.Remove(a); lock (_gone) _gone.Add(a.Id); }

        static Mutex OneWriter() { var m = new Mutex(false, @"Local\NAMU.LABS.WakeMesh.alarms" + (Kit.Portable ? "." + (uint)Kit.DataDir.ToLowerInvariant().GetHashCode() : "")); try { m.WaitOne(3000); } catch (AbandonedMutexException) { } return m; }
        /// <summary>저장. 읽은 뒤에 명령줄이 더한 알람이 파일에 있으면 지우지 않고 합침</summary>
        public static void Save()
        {
            using (var m = OneWriter())
                try
                {
                    if (ChangedOutside && ReadFile() is List<Alarm> disk) { var have = new HashSet<string>(All.Select(a => a.Id)); lock (_gone) All.AddRange(disk.Where(a => !have.Contains(a.Id) && !_gone.Contains(a.Id))); }
                    SaveFailed = !Keep.Write(FileName, All.Select(a => (object)a.ToJson())); _stamp = Stamp();
                }
                finally { try { m.ReleaseMutex(); } catch (ApplicationException) { } }
            Changed?.Invoke();
        }
        /// <summary>마지막 저장이 안 됐는지 (디스크가 꽉 참 등): 화면에 알림</summary>
        public static bool SaveFailed;
        /// <summary>명령줄: 읽고 → 바꾸고 → 저장하는 동안 다른 쪽이 끼어들지 않게</summary>
        public static T_ Edit<T_>(Func<T_> change) { using (var m = OneWriter()) try { Load(); return change(); } finally { try { m.ReleaseMutex(); } catch (ApplicationException) { } } }

        /// <summary>다음에 울릴 것 (이 PC 의 시각)</summary>
        public static (Alarm alarm, DateTime at)? Upcoming(DateTime now) => UpcomingUtc(Clock.Utc(now)) is var u && u != null ? (u.Value.alarm, Clock.Local(u.Value.at)) : ((Alarm, DateTime)?)null;
        public static (Alarm alarm, DateTime at)? UpcomingUtc(DateTime now)
        {
            (Alarm, DateTime)? best = null;
            foreach (var a in All) { var n = a.NextUtc(now); if (n != null && (best == null || n.Value < best.Value.Item2)) best = (a, n.Value); }
            return best;
        }

        // ── 시계: 1초마다. 늦게라도(10분 안) 울리고, 그보다 늦었으면 '놓친 알람' 으로 꼭 알림 ──
        public const int LateMinutes = 10;
        static DateTime _last; static int _beat;
        public static event Action<Alarm> Due;
        /// <summary>울리지 못하고 지나간 알람들 (알람, 울렸어야 할 이 PC 의 시각)</summary>
        public static event Action<List<(Alarm a, DateTime at)>> Missed;

        /// <summary>앱이 켜졌을 때: 꺼져 있던 동안 지나간 것부터 봄</summary>
        public static void Start()
        {
            var now = Clock.UtcNow; _last = now;
            if (DateTime.TryParse(Kit.Get("alive", ""), CultureInfo.InvariantCulture, DateTimeStyles.RoundtripKind, out var alive) && alive.Kind == DateTimeKind.Utc && alive < now) _last = alive < now.AddDays(-14) ? now.AddDays(-14) : alive;
        }
        static void Beat(DateTime now) { _beat = Environment.TickCount; Kit.Set("alive", now.ToString("o")); }
        /// <summary>끝낼 때</summary>
        public static void Stop() => Beat(Clock.UtcNow);

        public static void Tick()
        {
            var now = Clock.UtcNow; var from = _last; _last = now;
            if (from == default || now < from) from = now.AddSeconds(-1);   // 시계를 되돌림: 지난 것은 이미 울렸음 (FiredOn 으로 한 번 더 거름)
            List<(Alarm, DateTime)> missed = null; var due = new List<Alarm>(); bool save = false;
            foreach (var a in All.ToList())
            {
                DateTime? hit = null; var before = new List<DateTime>(); var at = from.AddMilliseconds(-1); string key = null, fired = a.FiredOn;
                if (string.CompareOrdinal(fired, Alarm.Key(Clock.Local(now).AddHours(3))) > 0) fired = "";   // 시계가 한동안 앞서 있었음: 그때 것을 믿으면 그날까지 울리지 않게 됨
                for (int i = 0; i < 400; i++)
                {
                    var n = a.NextUtc(at); if (n == null || n.Value > now) break; at = n.Value;
                    string k = a.AtUtc != null ? Alarm.Key(at) + "Z" : Alarm.Key(Local0(a, at)); if (string.CompareOrdinal(k, fired) <= 0) continue;
                    if (hit != null) before.Add(hit.Value); hit = at; key = k; if (a.Days == 0) break;
                }
                if (hit == null) continue;
                a.FiredOn = key; a.HitUtc = hit.Value; save = true; if (a.Days == 0 || a.AtUtc != null) { a.Enabled = false; if (a.Temp) Remove(a); }
                if ((now - hit.Value).TotalMinutes > LateMinutes) before.Add(hit.Value); else due.Add(a);
                if (before.Count > 0) (missed ?? (missed = new List<(Alarm, DateTime)>())).AddRange(before.Skip(Math.Max(0, before.Count - 7)).Select(x => (a, Clock.Local(x))));   // 여러 날 꺼져 있었으면 알람마다 최근 7번까지
            }
            if (save) Save();
            foreach (var a in due) { Kit.Log("알람 " + a.TimeText); Due?.Invoke(a); }
            if (missed != null) { Kit.Log("놓친 알람 " + missed.Count + "개"); Missed?.Invoke(missed.OrderBy(x => x.Item2).ToList()); }
            if (save || _beat == 0 || Environment.TickCount - _beat > 1800000 || Environment.TickCount < _beat) Beat(now);
        }
        /// <summary>그 순간이 '몇 월 며칠 몇 시' 회차인지 (없어진 시각이면 원래 적은 시각으로)</summary>
        static DateTime Local0(Alarm a, DateTime utc) { var l = Clock.Local(utc); return l.Date.AddHours(a.Hour).AddMinutes(a.Minute); }

        /// <summary>'다시 알림': 지금부터 minutes 분 뒤 한 번 (목록에는 '다시 알림' 표시, 울리면 지워짐)</summary>
        public static void Snooze(Alarm a, int minutes)
        {
            string of = a == null ? "" : a.SnoozeOf.Length > 0 ? a.SnoozeOf : a.Id, label = (a?.Label ?? "").Replace(" (snooze)", "").Replace(" (다시 알림)", "") + (I18n.En ? " (snooze)" : " (다시 알림)");
            foreach (var x in All.Where(x => x.Temp && of.Length > 0 && x.SnoozeOf == of).ToList()) Remove(x);      // 같은 알람의 다시 알림만 바꿈 (이름이 같은 다른 알람은 그대로)
            var n = In(minutes * 60, label, a?.Targets ?? ""); n.SnoozeOf = of; n.SoundPath = a?.SoundPath ?? ""; n.Chain = a?.Chain ?? 0;
            All.Add(n);
            Save();
        }

        /// <summary>빠른 알람(타이머): 지금부터 seconds 초 뒤 한 번 울리고 목록에서 지워짐</summary>
        public static Alarm In(int seconds, string label, string targets = "")
        {
            var utc = Clock.UtcNow.AddSeconds(Math.Max(1, seconds)); var at = Clock.Local(utc);
            return new Alarm { Hour = at.Hour, Minute = at.Minute, Days = 0, AtUtc = utc, Temp = true, Label = label ?? "", Targets = targets ?? "" };
        }
    }
}
