// 놓친 알람 알림: 소리 없이, 쓰던 창의 포커스를 가져오지 않고 화면 오른쪽 아래에 뜸. 확인을 누를 때까지 남음
using System;
using System.Collections.Generic;
using System.Drawing;
using System.Linq;
using System.Windows.Forms;
using NowKit;
using NowKit.UI;

namespace AlarmNow
{
    public sealed class MissedForm : ThemedForm
    {
        static MissedForm _cur;
        public static string Text_(List<History.Item> l, int max) => I18n.F("놓친 알람 {0}개", l.Count) + ": " + string.Join(", ", l.Take(max).Select(Line)) + (l.Count > max ? " …" : "");
        static string Line(History.Item x) => Clock.Local(x.At).ToString("M/d") + " " + x.Time + (x.Label.Length > 0 ? " " + x.Label : "");
        /// <summary>아직 확인하지 않은 것이 있으면 띄움 (이미 떠 있으면 새로 고침)</summary>
        public static void Tell()
        {
            var l = History.Unseen; if (l.Count == 0) return;
            try { _cur?.Close(); _cur = new MissedForm(l); _cur.Show(); } catch (Exception ex) { Kit.Log("놓친 알람 창: " + ex.Message); }
        }
        public MissedForm(List<History.Item> l)
        {
            T.DpiScale = T.FormScale(this); var t = T.Cur; Text = "WakeMesh"; NoActivateOnShow = true; TopMost = true; ShowInTaskbar = true; ShowMinMax = false; MinimizeBox = MaximizeBox = false; StartPosition = FormStartPosition.Manual;
            try { Icon = Icon.ExtractAssociatedIcon(Kit.ExePath); } catch { }
            var root = new FlowLayoutPanel { Dock = DockStyle.Fill, FlowDirection = FlowDirection.TopDown, WrapContents = false, BackColor = t.Window, Padding = new Padding(T.Dpi(22), T.Dpi(14), T.Dpi(22), T.Dpi(14)) }; int w = T.Dpi(360);
            Label Add(string s, Color c, Font f = null) { var x = new RawLabel { Raw = s, MaximumSize = new Size(w, 0), ForeColor = c, Font = f ?? t.Font, BackColor = Color.Transparent, Margin = new Padding(0, 0, 0, T.Dpi(6)) }; root.Controls.Add(x); return x; }
            Add(I18n.F("놓친 알람 {0}개", l.Count), t.Danger, t.Bold);
            foreach (var x in l.Skip(Math.Max(0, l.Count - 6))) Add(Line(x) + "  —  " + I18n.T(x.What == "silent" ? "울렸지만 아무도 끄지 않음" : "PC 가 꺼져 있거나 자고 있어 울리지 못함"), t.Text);
            if (!Link.Devices.Any(d => d.Guard)) Add(I18n.T("'기기' 에서 함께 지킴을 켜면 다음부터는 폰이 대신 울립니다."), t.SubText);
            var ok = new TButton("확인", BtnKind.Primary); ok.Click += (s, e) => { History.MarkSeen(); Close(); }; var see = new TButton("기록 보기", BtnKind.Normal); see.Click += (s, e) => { History.MarkSeen(); Close(); MainForm.Current?.ShowHistory(); };
            root.Controls.Add(L.Row(ok, see)); Controls.Add(root);
            ClientSize = new Size(w + T.Dpi(44), root.GetPreferredSize(new Size(w + T.Dpi(44), 0)).Height + T.Dpi(t.TitleHeight) + T.Dpi(6));
            var wa = Screen.PrimaryScreen.WorkingArea; Location = new Point(wa.Right - Width - T.Dpi(16), wa.Bottom - Height - T.Dpi(16)); FormClosed += (s, e) => { if (_cur == this) _cur = null; };
        }
    }
}
