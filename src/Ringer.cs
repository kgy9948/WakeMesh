// 울리기: 알람이 되면 고른 곳(이 PC · 기기들)에서 같이 울리고, 어디서든 '끄기' 나 '다시 알림'을 누르면 전부 멈춘다
using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Media;
using System.Windows.Forms;
using NowKit;
using NowKit.UI;

namespace AlarmNow
{
    public static class Ringer
    {
        /// <summary>기본 울릴 곳: all(전부) · pc(이 PC 만) · pick(고른 것: targets.list)</summary>
        public static string Mode { get => Kit.Get("targets.mode", "all"); set => Kit.Set("targets.mode", value); }
        public static List<string> Picked
        {
            get => Kit.Get("targets.list", "pc").Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries).ToList();
            set => Kit.Set("targets.list", string.Join(",", value));
        }
        public static int SnoozeMinutes { get => (int)Kit.GetNum("snooze", 5); set => Kit.Set("snooze", value); }
        public static int MaxMinutes { get => (int)Kit.GetNum("ring.max", 10); set => Kit.Set("ring.max", value); }
        public static string Sound { get => Kit.Get("sound", ""); set => Kit.Set("sound", value); }
        /// <summary>PC 알람 음량 (이 앱만, 0~100 %)</summary>
        public static int Volume { get => (int)Kit.GetNum("volume", 100); set => Kit.Set("volume", value); }
        /// <summary>점점 커지는 소리: 이 초 동안 작게 시작해 커짐 (0 = 끔)</summary>
        public static int FadeSeconds { get => (int)Kit.GetNum("ring.fade", 0); set => Kit.Set("ring.fade", value); }
        /// <summary>이 PC 에서는 울리지 않음 (기기들만)</summary>
        public static bool PcMute { get => Kit.GetBool("pc.mute", false); set => Kit.Set("pc.mute", value); }

        /// <summary>알람 하나가 울릴 곳 (pc = 이 PC, 나머지 = 기기 id)</summary>
        public static List<string> TargetsOf(Alarm a)
        {
            string t = string.IsNullOrEmpty(a?.Targets) ? (Mode == "pick" ? string.Join(",", Picked) : Mode) : a.Targets;
            var all = new List<string> { "pc" }; all.AddRange(Link.Devices.Select(d => d.Id));
            List<string> list;
            if (t == "all") list = all;
            else if (t == "pc") list = new List<string> { "pc" };
            else { list = t.Split(',').Where(all.Contains).ToList(); if (list.Count == 0) list = new List<string> { "pc" }; }
            return list.Where(Rings).ToList();   // '울리지 않음'으로 둔 곳은 빼기
        }

        /// <summary>그곳에서 울려도 되나 (기기 · PC 의 '울리지 않음')</summary>
        public static bool Rings(string id) => id == "pc" ? !PcMute : Link.Devices.FirstOrDefault(d => d.Id == id) is Device d && !d.Mute;

        public static string TargetsText(string targets)
        {
            if (string.IsNullOrEmpty(targets)) return I18n.T("기본") + " (" + TargetsText(Mode == "pick" ? string.Join(",", Picked) : Mode) + ")";
            if (targets == "all") return I18n.T("전부");
            if (targets == "pc") return I18n.T("이 PC");
            return string.Join(" · ", targets.Split(',').Select(id => id == "pc" ? I18n.T("이 PC") : Link.Devices.FirstOrDefault(d => d.Id == id)?.Name ?? "?"));
        }

        // ── 지금 울리는 것 ──
        /// <summary>울리는 것 하나. 겹치면 Session 하나에 여러 개 (나중 것이 먼저 것을 말없이 지우지 않게)</summary>
        sealed class Item { public string Id, Time; public Alarm Alarm; public Device Origin; public HashSet<Device> Devices = new HashSet<Device>(); public string G = ""; }
        sealed class Session { public List<Item> Items = new List<Item>(); public RingForm Form; public Timer Stop, Chain; public DateTime Start; public bool OnPc; public volatile bool Over; }
        static Session _cur;
        static Control _ui;   // UI 스레드로 넘기기
        public static bool Ringing => _cur != null;

        public static void Init(Control ui)
        {
            _ui = ui;
            Link.Reply += (d, id, what) => _ui.BeginInvoke(new Action(() =>
            {
                if (_cur == null || !_cur.Items.Any(x => x.Id == id)) return;
                if (what == "dismiss") End(false, d.Name);
                else if (what == "snooze") End(true, d.Name);
            }));
            Link.RemoteRing += (d, id, label, time) => _ui.BeginInvoke(new Action(() => RingFrom(d, id, label, time)));
            Link.GuardSeen += (d, g) => _ui.BeginInvoke(new Action(() => BackOver(d, g)));
        }

        /// <summary>폰(시계 앱)에서 알람이 울림 → 이 PC 와 다른 기기도 같이 (그 폰은 이미 울리는 중)</summary>
        public static void RingFrom(Device origin, string id, string label, string time)
        {
            if (origin == null || string.IsNullOrEmpty(id)) return;
            if (!origin.Share) { Kit.Log("함께 울리지 않도록 설정된 기기의 알람"); return; }
            if (_cur != null && _cur.Items.Any(x => x.Id == id)) return;
            var now = Clock.Now;
            var a = new Alarm { Hour = now.Hour, Minute = now.Minute, Label = string.IsNullOrWhiteSpace(label) ? I18n.T("알람") : label, Days = 0 };
            var devs = Link.Devices.Where(d => d != origin && !d.Mute && !string.IsNullOrEmpty(d.Name)).ToList();
            Start(a, id, devs, !PcMute, origin, time);
        }

        public static void Ring(Alarm a)
        {
            var targets = TargetsOf(a);
            if (targets.Count == 0 && a.Chain == 0) { Kit.Log("울릴 곳이 없음 (모두 '울리지 않음')"); History.Add("missed", a.TimeText, a.Label, I18n.T("울릴 곳이 모두 꺼져 있음")); return; }
            Start(a, a.Id + "-" + Clock.Now.ToString("HHmmss"), Link.Devices.Where(d => targets.Contains(d.Id)).ToList(), targets.Contains("pc"), null, a.TimeText);
        }

        static void SendRing(Session s, Item it, IEnumerable<Device> to)
        {
            string from = it.Origin?.Name ?? Environment.MachineName;
            var msg = new Dictionary<string, object> { ["t"] = "ring", ["id"] = it.Id, ["label"] = it.Alarm.Label ?? "", ["time"] = it.Time, ["from"] = from, ["max"] = (double)(MaxMinutes * 60 + it.Alarm.Chain * 60), ["snooze"] = (double)SnoozeMinutes };
            if (it.G.Length > 0) msg["g"] = it.G;
            foreach (var d in to.ToList())
                if (it.Devices.Add(d))
                    Link.SendSure(d, new Dictionary<string, object>(msg), () => !s.Over).ContinueWith(x =>
                    {
                        if (s.Over || x.IsFaulted || x.Result) return;
                        Kit.Log("기기에 알리지 못함"); _ui.BeginInvoke(new Action(() => { if (!s.Over) s.Form?.Note(I18n.F("{0} 에는 알리지 못했습니다 (인터넷 연결을 확인하세요)", d.Name)); }));
                    });
        }

        static void Start(Alarm a, string id, List<Device> devices, bool onPc, Device origin, string time)
        {
            var s = _cur; bool fresh = s == null; if (fresh) _cur = s = new Session { Start = Clock.UtcNow };
            var it = new Item { Id = id, Alarm = a, Origin = origin, Time = time }; s.Items.Add(it);
            if (origin == null && a.HitUtc != default) { it.G = Link.PlanKey(a, a.HitUtc); Kit.Set("ring.now", a.HitUtc.ToString("o") + "|" + a.Label); a.HitUtc = default; }
            SendRing(s, it, devices);
            if (onPc) ShowHere(s, it);
            Labs.RingStarted(s.OnPc);
            s.Stop?.Dispose(); s.Stop = new Timer { Interval = (Math.Max(1, MaxMinutes) + s.Items.Max(x => x.Alarm.Chain)) * 60000 };
            s.Stop.Tick += (o, e) => { Kit.Log("알람이 오래 꺼지지 않아 멈춤"); End(false, null, silent: true); };
            s.Stop.Start();
            int chain = s.Items.Where(x => x.Alarm.Chain > 0).Select(x => x.Alarm.Chain).DefaultIfEmpty(0).Min();
            if (chain > 0 && s.Chain == null) { s.Chain = new Timer { Interval = chain * 60000 }; s.Chain.Tick += (o, e) => { s.Chain.Stop(); Louder(s); }; s.Chain.Start(); }
            Kit.Log("울림" + (origin != null ? " (다른 기기에서 시작)" : "") + " → " + (s.OnPc ? "PC + " : "") + "기기 " + devices.Count);
        }

        /// <summary>이 PC 의 알람 창과 소리. 창을 못 띄우면 소리라도</summary>
        static void ShowHere(Session s, Item it)
        {
            s.OnPc = true;
            try
            {
                if (s.Form != null && !s.Form.IsDisposed) { s.Form.Also(it.Alarm, it.Time, it.Origin?.Name); return; }
                s.Form = new RingForm(it.Alarm, () => End(false, null), () => End(true, null), it.Origin?.Name, it.Time); s.Form.Show();
            }
            catch (Exception ex) { Kit.Log("알람 창을 띄우지 못함: " + ex.Message); if (s.Form == null || s.Form.IsDisposed) { s.Form = null; _bare?.Dispose(); _bare = new Sound(SoundFile(it.Alarm), true, Volume, 0); } }
        }
        static Sound _bare;

        /// <summary>늦잠 사슬: 아무도 끄지 않았으므로 연결된 모든 기기와 이 PC 에서, 가장 크게</summary>
        static void Louder(Session s)
        {
            if (s != _cur || s.Over) return; Kit.Log("아무도 끄지 않아 모두 울림");
            var all = Link.Devices.Where(d => !string.IsNullOrEmpty(d.Name)).ToList();
            foreach (var it in s.Items.Where(x => x.Alarm.Chain > 0).ToList()) { SendRing(s, it, all.Where(d => d != it.Origin)); if (!s.OnPc) ShowHere(s, it); }
            s.Form?.Louder(); Labs.RingStarted(true);
        }

        /// <summary>울리던 중에 앱이나 PC 가 꺼졌으면 (10분 안) 다시 울림</summary>
        public static void Again()
        {
            var p = Kit.Get("ring.now").Split(new[] { '|' }, 2); if (p.Length != 2) return; Kit.Set("ring.now", null);
            if (!DateTime.TryParse(p[0], System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.RoundtripKind, out var at)) return; var late = Clock.UtcNow - at; if (late.TotalMinutes < 0 || late.TotalMinutes > Alarms.LateMinutes) return;
            var l = Clock.Local(at); Kit.Log("울리던 중에 꺼져 다시 울림"); Ring(new Alarm { Hour = l.Hour, Minute = l.Minute, Label = p[1], HitUtc = at });
        }

        /// <summary>울리는 알람을 끔 (명령줄 stop)</summary>
        public static void Stop() => End(false, null);

        /// <summary>끝내기 (어디서 눌렀든 전부). snooze = 다시 알림, silent = 아무도 끄지 않아 저절로 멈춤</summary>
        static void End(bool snooze, string by, bool silent = false)
        {
            var s = _cur; if (s == null) return;
            _cur = null; s.Over = true; if (Kit.Get("ring.now").Length > 0) Kit.Set("ring.now", null);
            s.Stop?.Dispose(); s.Chain?.Dispose();
            try { Labs.RingEnded(); } catch (Exception ex) { Kit.Log("울림 끝내기: " + ex.Message); }
            try { s.Form?.CloseQuiet(); } catch { }
            _bare?.Dispose(); _bare = null;
            int sec = (int)Math.Max(0, (Clock.UtcNow - s.Start).TotalSeconds); var until = Clock.UtcNow.AddMinutes(1);
            foreach (var it in s.Items)
            {
                var stopTo = it.Devices.ToList(); if (it.Origin != null && by != it.Origin.Name) stopTo.Add(it.Origin);   // 폰 시계 앱 알람도 끄기 (또는 다시 알림)
                foreach (var d in stopTo) _ = Link.SendSure(d, new Dictionary<string, object> { ["t"] = "stop", ["id"] = it.Id, ["by"] = by ?? Environment.MachineName, ["snooze"] = snooze, ["g"] = it.G }, () => Clock.UtcNow < until);
                if (snooze && it.Origin == null) Alarms.Snooze(it.Alarm, SnoozeMinutes);   // 폰 알람의 다시 알림은 폰 시계 앱이 맡음
                History.Add(silent ? "silent" : snooze ? "snooze" : "off", it.Time, it.Alarm.Label, silent ? "" : by ?? I18n.T("이 PC"), sec);
            }
            Kit.Log(silent ? "저절로 멈춤" : (snooze ? "다시 알림" : "끔") + (by != null ? " (다른 기기에서)" : " (PC 에서)"));
        }

        // ── 함께 지킴 (거꾸로): 폰이 맡긴 알람이 제때 울리지 않으면 이 PC 가 대신 ──
        static readonly HashSet<string> BackDone = new HashSet<string>();
        /// <summary>그 회차는 끝남 (폰이 울렸거나 여기서 대신 울렸음): 맡은 목록에서도 지움 → 앱을 다시 켜도 또 울리지 않음. 처음이면 true</summary>
        static bool BackOver(Device d, string g)
        {
            lock (BackDone) { if (BackDone.Count > 500) BackDone.Clear(); if (!BackDone.Add(d.Id + g)) return false; }
            if (d.Plan.Any(x => x.G == g)) { d.Plan = d.Plan.Where(x => x.G != g).ToList(); Link.Save(); } return true;
        }
        /// <summary>폰에서 온 울림을 기다려 주는 시간 (초)</summary>
        public const int BackGrace = 75;
        public static void GuardTick()
        {
            long now = new DateTimeOffset(Clock.UtcNow).ToUnixTimeSeconds();
            foreach (var d in Link.Devices)
                if (d.GuardBack)
                    foreach (var x in d.Plan.ToList())
                    {
                        if (now < x.At + BackGrace || now > x.At + 600) continue;
                        if (!BackOver(d, x.G)) continue;
                        var at = Clock.Local(DateTimeOffset.FromUnixTimeSeconds(x.At).UtcDateTime); string time = at.ToString("HH:mm");
                        Kit.Log("기기가 제때 울리지 않아 대신 울림");
                        Start(new Alarm { Hour = at.Hour, Minute = at.Minute, Label = (x.Label.Length > 0 ? x.Label : I18n.T("알람")) + " · " + I18n.F("{0} 에서 울린 소식이 없어 대신 울립니다", d.Name) }, "gb-" + Guid.NewGuid().ToString("N").Substring(0, 8), new List<Device>(), true, null, time);
                    }
        }

        // ── 소리 ──
        public static List<string> Sounds()
        {
            var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "Media");
            try { return Directory.GetFiles(dir, "Alarm*.wav").Concat(Directory.GetFiles(dir, "Ring*.wav")).OrderBy(x => x).ToList(); }
            catch { return new List<string>(); }
        }
        public static string SoundFile(Alarm a = null)
        {
            if (!string.IsNullOrEmpty(a?.SoundPath) && File.Exists(a.SoundPath)) return a.SoundPath;
            var s = Sound;
            if (!string.IsNullOrEmpty(s) && File.Exists(s)) return s;
            return Sounds().FirstOrDefault();
        }
        public const string SoundFilter = "*.wav;*.mp3;*.wma;*.m4a;*.aac;*.flac;*.ogg";
    }

    /// <summary>PC 에서 울리는 창: 큰 시각 · 이름 · 끄기 · 다시 알림. 맨 위에 뜨고 소리를 되풀이</summary>
    public sealed class RingForm : ThemedForm
    {
        readonly Sound _sound;
        readonly Timer _talk;
        readonly RawLabel _label; readonly Label _note;
        bool _quiet; int _shownAt;
        /// <summary>뜬 지 1초 안에 눌린 것은 무시: 글을 쓰던 중의 스페이스 · 엔터가 알람을 말없이 꺼 버리지 않게</summary>
        bool TooSoon => !DevShot.On && Environment.TickCount - _shownAt < 1000;
        static string LabelOf(Alarm a, string from) => (string.IsNullOrEmpty(a.Label) ? I18n.T("알람") : a.Label) + (from != null ? "\n" + I18n.F("{0} 에서 울리는 알람", from) : "");
        /// <summary>울리는 중에 다른 알람도 시각이 됨 → 같은 창에 함께 적음</summary>
        public void Also(Alarm a, string time, string from) { _label.Raw += "\n+ " + time + "  " + LabelOf(a, from).Replace("\n", " · "); Fit(); Activate(); }
        public void Note(string s) { _note.Text = s; _note.Visible = true; Fit(); }
        public void Louder() { _sound?.Full(); Note(I18n.T("아무도 끄지 않아 연결된 모든 곳에서 울리는 중입니다.")); }
        void Fit() { var root = Controls.OfType<FlowLayoutPanel>().First(); int h = root.GetPreferredSize(new Size(ClientSize.Width, 0)).Height + T.Dpi(T.Cur.TitleHeight) + T.Dpi(10); var wa = Screen.FromControl(this).WorkingArea; if (h > ClientSize.Height) ClientSize = new Size(ClientSize.Width, Math.Min(h, wa.Height - 60)); }
        public RingForm(Alarm a, Action dismiss, Action snooze, string from = null, string when = null)
        {
            T.DpiScale = T.FormScale(this);
            var t = T.Cur;
            Text = "WakeMesh"; TopMost = true; ShowInTaskbar = true; StartPosition = FormStartPosition.CenterScreen;
            MinimizeBox = MaximizeBox = false; ShowMinMax = false;
            try { Icon = Icon.ExtractAssociatedIcon(Kit.ExePath); } catch { }
            ClientSize = new Size(T.Dpi(440), T.Dpi(300));
            var root = new FlowLayoutPanel { Dock = DockStyle.Fill, FlowDirection = FlowDirection.TopDown, WrapContents = false, BackColor = t.Window, Padding = new Padding(T.Dpi(28), T.Dpi(20), T.Dpi(28), T.Dpi(16)) };
            var time = new Label { Text = when ?? DateTime.Now.ToString("HH:mm"), AutoSize = true, Font = new Font(t.Font.FontFamily, 44f, FontStyle.Bold), ForeColor = t.Accent, BackColor = Color.Transparent };
            var label = _label = new RawLabel { Raw = LabelOf(a, from), MaximumSize = new Size(T.Dpi(380), 0), Font = new Font(t.Font.FontFamily, 16f), ForeColor = t.Text, BackColor = Color.Transparent, Margin = new Padding(0, T.Dpi(2), 0, T.Dpi(18)) };
            var off = new TButton("끄기", BtnKind.Primary, "") { Width = T.Dpi(180), Height = T.Dpi(44) };
            var sn = new TButton(I18n.F("{0}분 뒤 다시", Ringer.SnoozeMinutes), BtnKind.Normal, "") { Width = T.Dpi(180), Height = T.Dpi(44) };
            // 🧪 실험실: 끄려면 계산 문제
            Labs.MathQuiz quiz = Labs.Math ? new Labs.MathQuiz() : null;
            TInput answer = null; Label qLabel = null;
            void TryDismiss()
            {
                if (TooSoon) return;
                if (quiz != null && !quiz.Check(answer.Text)) { qLabel.Text = I18n.F("틀렸습니다. 다시: {0} = ?", quiz.Question); answer.Text = ""; answer.Box.Focus(); return; }
                dismiss();
            }
            off.Click += (s, e) => TryDismiss();
            sn.Click += (s, e) => { if (!TooSoon) snooze(); };
            root.Controls.Add(time); root.Controls.Add(label);
            if (quiz != null)
            {
                qLabel = L.Text(I18n.F("끄려면 계산하세요: {0} = ?", quiz.Question));
                answer = new TInput(140);
                answer.Box.KeyDown += (s, e) => { if (e.KeyCode == Keys.Enter) { e.SuppressKeyPress = true; TryDismiss(); } };
                root.Controls.Add(qLabel); root.Controls.Add(answer);
                ClientSize = new Size(ClientSize.Width, ClientSize.Height + T.Dpi(80));
            }
            root.Controls.Add(L.Row(off, sn));
            _note = new Label { AutoSize = true, MaximumSize = new Size(T.Dpi(380), 0), ForeColor = t.Warn, BackColor = Color.Transparent, Visible = false, Margin = new Padding(0, T.Dpi(8), 0, 0) }; root.Controls.Add(_note);
            Controls.Add(root);
            FormClosing += (s, e) => { if (!_quiet) { if (e.CloseReason == CloseReason.UserClosing && (quiz != null || TooSoon)) { e.Cancel = true; return; } _quiet = true; dismiss(); } };
            if (!DevShot.On) _sound = new Sound(Ringer.SoundFile(a), true, Ringer.Volume, Ringer.FadeSeconds);
            // 🧪 실험실: 알람 이름 읽어 주기 (처음 한 번 + 30초마다)
            if (Labs.Speak && !DevShot.On)
            {
                string say = Labs.SpeechText(a, from);
                Shown += (s, e) => Labs.Say(say, _sound);
                _talk = new Timer { Interval = 30000 }; _talk.Tick += (s, e) => Labs.Say(say, _sound); _talk.Start();
            }
            _shownAt = Environment.TickCount; Shown += (s, e) => { _shownAt = Environment.TickCount; Activate(); FlashWindow(); answer?.Box.Focus(); };
        }
        void FlashWindow() { try { FlashWindowEx(Handle); } catch { } }
        static void FlashWindowEx(IntPtr h) { var fi = new FLASHWINFO { cbSize = (uint)System.Runtime.InteropServices.Marshal.SizeOf(typeof(FLASHWINFO)), hwnd = h, dwFlags = 3 | 12, uCount = uint.MaxValue }; FlashWindowEx(ref fi); }
        [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)] struct FLASHWINFO { public uint cbSize; public IntPtr hwnd; public uint dwFlags, uCount, dwTimeout; }
        [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool FlashWindowEx(ref FLASHWINFO fi);

        public void CloseQuiet() { _quiet = true; StopSound(); Close(); }
        void StopSound() { try { _talk?.Stop(); _talk?.Dispose(); } catch { } try { _sound?.Dispose(); } catch { } Labs.Hush(); }
        protected override void OnFormClosed(FormClosedEventArgs e) { StopSound(); base.OnFormClosed(e); }
    }
}
