// PC 알람 소리: Windows MCI(winmm)로 WAV · MP3 · WMA 등 아무 소리 파일을 되풀이 재생하고, 이 앱만의 음량 · 점점 커지기를 조절.
// MCI 로 열지 못하면 예전처럼 SoundPlayer(WAV) → 그것도 안 되면 Windows 기본 소리.
using System;
using System.IO;
using System.Media;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows.Forms;
using NowKit;

namespace AlarmNow
{
    public sealed class Sound : IDisposable
    {
        [DllImport("winmm.dll", CharSet = CharSet.Unicode)] static extern int mciSendString(string cmd, StringBuilder ret, int retLen, IntPtr cb);
        static int _n;

        readonly string _alias;
        bool _mci, _loop, _disposed;
        SoundPlayer _wav;
        Timer _timer;
        DateTime _start;
        int _fadeSec, _volume = 1000, _duck = 1000;

        static string Q(string path) => "\"" + path.Replace("\"", "") + "\"";
        static string Mci(string cmd) { var sb = new StringBuilder(128); int r = mciSendString(cmd, sb, sb.Capacity, IntPtr.Zero); return r == 0 ? sb.ToString() : null; }

        /// <param name="volume">0~100 (%)</param>
        /// <param name="fadeSec">0 = 바로 그 음량, 그 밖 = 이 초 동안 작게 시작해 점점 커짐</param>
        /// <param name="maxSec">미리 듣기: 이 초 뒤 저절로 멈춤 (0 = 계속)</param>
        public Sound(string file, bool loop, int volume = 100, int fadeSec = 0, int maxSec = 0)
        {
            if (Test != null) { _loop = loop; File.AppendAllText(Test, "on " + Path.GetFileName(file ?? "-") + " loop=" + loop + "\r\n"); return; }
            _alias = "alarmnow" + (++_n);
            _loop = loop;
            _volume = Math.Max(0, Math.Min(100, volume)) * 10;
            _fadeSec = Math.Max(0, fadeSec);
            _start = DateTime.Now;
            if (!string.IsNullOrEmpty(file) && File.Exists(file) && Mci("open " + Q(file) + " type mpegvideo alias " + _alias) != null)
            {
                _mci = true;
                ApplyVolume();
                Mci("play " + _alias + " from 0");
                _timer = new Timer { Interval = 250 };
                _timer.Tick += (s, e) => Pump(maxSec);
                _timer.Start();
                return;
            }
            if (!string.IsNullOrEmpty(file)) Kit.Log("MCI 로 열지 못해 기본 방식으로 재생");
            try
            {
                if (file != null && File.Exists(file) && file.EndsWith(".wav", StringComparison.OrdinalIgnoreCase)) { _wav = new SoundPlayer(file); if (loop) _wav.PlayLooping(); else _wav.Play(); }
                else Beep();
            }
            catch (Exception ex) { Kit.Log("소리 재생 실패: " + ex.Message); Beep(); }
        }
        /// <summary>(시험용) 소리 대신 이 파일에 적음: 환경 변수 WAKEMESH_TEST_SOUND</summary>
        static readonly string Test = Environment.GetEnvironmentVariable("WAKEMESH_TEST_SOUND") is string s && s.Length > 0 ? s : null;
        /// <summary>마지막 수단: Windows 기본 소리를 되풀이 (한 번만 울리고 조용해지지 않게)</summary>
        void Beep()
        {
            try { SystemSounds.Exclamation.Play(); } catch { }
            if (!_loop || _beep != null || _disposed) return; _beep = new Timer { Interval = 1800 }; _beep.Tick += (s, e) => { try { SystemSounds.Exclamation.Play(); } catch { } }; _beep.Start();
        }
        Timer _beep; int _dead;
        /// <summary>점점 크게 · 이 앱의 음량을 무시하고 가장 크게</summary>
        public void Full() { _volume = 1000; _fadeSec = 0; ApplyVolume(); if (Test != null) File.AppendAllText(Test, "full\r\n"); }

        /// <summary>MCI 로 실제로 재생 중인지 (시험용)</summary>
        public bool UsesMci => _mci;
        public string Mode => _mci ? Mci("status " + _alias + " mode") : null;

        /// <summary>말하는 동안 잠깐 작게 (0~100 %)</summary>
        public void Duck(int percent) { _duck = Math.Max(0, Math.Min(100, percent)) * 10; ApplyVolume(); }

        int CurrentVolume()
        {
            int v = _volume;
            if (_fadeSec > 0)
            {
                double k = Math.Min(1.0, (DateTime.Now - _start).TotalSeconds / _fadeSec);
                v = (int)(_volume * (0.12 + 0.88 * k));   // 12 % 에서 시작
            }
            return v * _duck / 1000;
        }
        void ApplyVolume() { if (_mci) Mci("setaudio " + _alias + " volume to " + CurrentVolume()); }

        void Pump(int maxSec)
        {
            if (_disposed) return;
            if (maxSec > 0 && (DateTime.Now - _start).TotalSeconds >= maxSec) { Dispose(); return; }
            ApplyVolume();
            var mode = Mci("status " + _alias + " mode");
            // 재생 장치가 사라졌거나 (헤드폰을 뽑음 · 블루투스 끊김) 파일을 더 읽지 못하면 기본 소리로라도 계속
            if (mode == null || mode == "not ready") { if (_loop && ++_dead == 8) { Kit.Log("소리가 끊겨 기본 소리로 바꿈"); Beep(); } return; }
            _dead = 0; if (mode == "playing" && _beep != null) { _beep.Dispose(); _beep = null; }
            if (mode == "stopped") { if (_loop) Mci("play " + _alias + " from 0"); else Dispose(); }
        }

        public void Dispose()
        {
            if (_disposed) return;
            _disposed = true; if (Test != null) File.AppendAllText(Test, "off\r\n");
            try { _beep?.Stop(); _beep?.Dispose(); } catch { }
            try { _timer?.Stop(); _timer?.Dispose(); } catch { }
            if (_mci) { Mci("stop " + _alias); Mci("close " + _alias); }
            try { _wav?.Stop(); _wav?.Dispose(); } catch { }
        }

        // ── 미리 듣기 (설정) : 한 번에 하나만 ──
        static Sound _preview;
        public static void Preview(string file, int volume)
        {
            _preview?.Dispose();
            _preview = new Sound(file, false, volume, 0, 8);
        }
        public static void StopPreview() { _preview?.Dispose(); _preview = null; }
    }
}
