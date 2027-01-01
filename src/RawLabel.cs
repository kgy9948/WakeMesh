// 사람이 지은 이름(알람 이름 · 기기 이름)을 그대로 보이는 글자: 영어 화면에서 이름 속의 아는 낱말만 영어로 바뀌지 않게
using System;
using System.Windows.Forms;

namespace AlarmNow
{
    public sealed class RawLabel : Label
    {
        string _raw = "";
        public string Raw { get => _raw; set { _raw = value ?? ""; Text = _raw; } }
        public RawLabel() { UseMnemonic = false; AutoSize = true; BackColor = System.Drawing.Color.Transparent; }
        protected override void OnTextChanged(EventArgs e) { base.OnTextChanged(e); if (Text != _raw) Text = _raw; }
        /// <summary>같은 모양의 글자로 바꿔 만듦</summary>
        public static RawLabel Like(Label l, string s) { var r = new RawLabel { Font = l.Font, ForeColor = l.ForeColor, MaximumSize = l.MaximumSize, Margin = l.Margin, Raw = s }; l.Dispose(); return r; }
    }
}
