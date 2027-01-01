// 울림 기록: 언제 울렸고 얼마 만에 어디서 껐는지, 놓친 것은 없는지. 이 PC 에만 남고 밖으로 보내지 않음 (data\history.json, 최근 400개)
using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using NowKit;

namespace AlarmNow
{
    public static class History
    {
        /// <summary>off 껐음 · snooze 다시 알림 · missed 울리지 못함 · silent 울렸지만 아무도 안 끔 · guard 다른 기기가 대신 울림</summary>
        public sealed class Item { public DateTime At; public string What, Time = "", Label = "", By = ""; public int Seconds; public bool New; }
        static List<Item> _l; static readonly object L = new object(); const string FileName = "history.json";
        public static event Action Changed;
        public static bool On { get => Kit.GetBool("history", true); set => Kit.Set("history", value); }

        static List<Item> Get()
        {
            if (_l != null) return _l;
            return _l = (Keep.Read(FileName) ?? new List<object>()).Where(o => MiniJson.Obj(o) != null).Select(o => new Item
            {
                At = DateTime.TryParse(MiniJson.Str(o, "at"), CultureInfo.InvariantCulture, DateTimeStyles.RoundtripKind, out var d) ? d.ToUniversalTime() : DateTime.MinValue, What = MiniJson.Str(o, "what") ?? "", Time = MiniJson.Str(o, "time") ?? "", Label = MiniJson.Str(o, "label") ?? "", By = MiniJson.Str(o, "by") ?? "",
                Seconds = (int)Math.Max(0, Math.Min(1e6, MiniJson.Num(o, 0, "s"))), New = MiniJson.Bool(o, false, "new")
            }).Where(x => x.At != DateTime.MinValue).ToList();
        }
        public static List<Item> All { get { lock (L) return Get().ToList(); } }
        /// <summary>아직 '확인' 을 누르지 않은 놓친 알람</summary>
        public static List<Item> Unseen { get { lock (L) return Get().Where(x => x.New).ToList(); } }
        static void Save() => Keep.Write(FileName, _l.Select(x => (object)new Dictionary<string, object> { ["at"] = x.At.ToString("o"), ["what"] = x.What, ["time"] = x.Time, ["label"] = x.Label, ["by"] = x.By, ["s"] = (double)x.Seconds, ["new"] = x.New }));

        /// <summary>놓친 것은 기록을 꺼 두어도 남김 (알려 주어야 하므로)</summary>
        public static void Add(string what, string time, string label, string by, int seconds = 0, DateTime? at = null)
        {
            bool bad = what == "missed" || what == "silent"; if (!On && !bad) return;
            lock (L) { Get().Add(new Item { At = at ?? Clock.UtcNow, What = what, Time = time ?? "", Label = label ?? "", By = by ?? "", Seconds = seconds, New = bad }); if (_l.Count > 400) _l.RemoveRange(0, _l.Count - 400); Save(); }
            Changed?.Invoke();
        }
        public static void MarkSeen() { lock (L) { foreach (var x in Get()) x.New = false; if (!On) _l.Clear(); Save(); } Changed?.Invoke(); }
        public static void Clear() { lock (L) { Get().Clear(); Save(); } Changed?.Invoke(); }

        public static string Name(string what) => what == "off" ? "껐음" : what == "snooze" ? "다시 알림" : what == "missed" ? "울리지 못함" : what == "silent" ? "아무도 끄지 않음" : what == "guard" ? "대신 울림" : what;
        /// <summary>최근 7일 셈: 울린 수 · 끄기까지 걸린 가운데 값(초) · 다시 알림 · 놓침</summary>
        public static (int rang, int median, int snoozed, int missed) Week()
        {
            var from = Clock.UtcNow.AddDays(-7); var l = All.Where(x => x.At >= from).ToList(); var s = l.Where(x => x.What == "off").Select(x => x.Seconds).OrderBy(x => x).ToList();
            return (l.Count(x => x.What == "off" || x.What == "silent" || x.What == "guard"), s.Count == 0 ? 0 : s[s.Count / 2], l.Count(x => x.What == "snooze"), l.Count(x => x.What == "missed" || x.What == "silent"));
        }
    }
}
