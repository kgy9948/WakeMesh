// 잃으면 안 되는 작은 파일 (알람 · 기기 · 기록): 디스크까지 쓴 다음에 바꿔 넣고, 바로 전 것을 하나 남김
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;
using NowKit;

namespace AlarmNow
{
    public static class Keep
    {
        public static string PathOf(string name) => Path.Combine(Kit.DataDir, name);
        static readonly object Gate = new object();

        /// <summary>목록 읽기. 깨졌으면 그것은 .broken 으로 남기고 바로 전에 저장한 것을 읽음. 파일이 없거나 둘 다 못 읽으면 null</summary>
        public static List<object> Read(string name)
        {
            string f = PathOf(name);
            lock (Gate)
                foreach (var p in new[] { f, f + ".bak" })
                {
                    for (int i = 0; i < 5 && File.Exists(p); i++)
                    {
                        if (i > 0) Thread.Sleep(40);
                        try { if (MiniJson.Arr(MiniJson.Parse(File.ReadAllText(p, Encoding.UTF8))) is List<object> l) { if (p != f) Kit.Log(name + ": 바로 전에 저장한 것으로 이어 갑니다"); return l; } break; }
                        catch (IOException) { }                      // 다른 프로그램(백신 · 동기화)이 잠깐 붙잡음
                        catch (UnauthorizedAccessException) { }
                        catch (Exception ex) { Kit.Log(name + " 읽기 실패: " + ex.Message); break; }
                    }
                    if (p == f && File.Exists(f)) try { File.Copy(f, f + ".broken", true); } catch { }
                }
            return null;
        }
        /// <summary>저장. 못 하면 false (옛 파일은 그대로)</summary>
        public static bool Write(string name, IEnumerable<object> list)
        {
            string f = PathOf(name), t = f + ".tmp";
            lock (Gate)
                try
                {
                    var b = new UTF8Encoding(false).GetBytes(MiniJson.Write(list.ToList()));
                    using (var s = new FileStream(t, FileMode.Create, FileAccess.Write, FileShare.None)) { s.Write(b, 0, b.Length); s.Flush(true); }
                    for (int i = 0; ; i++)
                        try { if (File.Exists(f)) File.Replace(t, f, f + ".bak"); else File.Move(t, f); return true; }
                        catch (IOException) when (i < 5) { Thread.Sleep(40); }
                }
                catch (Exception ex) { Kit.Log(name + " 저장 실패: " + ex.Message); return false; }
        }
    }
}
