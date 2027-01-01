// 폰 · 웨어러블 연결: QR 로 페어링한 기기마다 비밀 키 + 토픽 두 개 (PC→기기 · 기기→PC)
// 메시지는 "an1." + base64url(iv16 | AES-256-CBC 암호문 | HMAC-SHA256 32) — 중계 서버(기본 ntfy.sh)는 암호문만 본다.
// (.NET Framework 에는 AES-GCM 이 없어 암호화 후 HMAC 방식. 폰 앱도 같은 방식)
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using NowKit;

namespace AlarmNow
{
    public sealed class Device
    {
        public string Id, Name = "", Key, Down, Up, Server;
        public DateTime Paired, LastSeen;
        /// <summary>이 기기에서는 울리지 않음 (PC 알람 · 다른 기기 알람 모두)</summary>
        public bool Mute;
        /// <summary>이 기기(폰 시계 앱)의 알람이 울리면 PC · 다른 기기도 같이 울림</summary>
        public bool Share = true;
        /// <summary>함께 지킴: PC 가 꺼져 있거나 인터넷이 끊겨 울리지 못하면 이 기기가 대신 울림 (다음 알람들을 미리 맡겨 둠)</summary>
        public bool Guard;
        /// <summary>거꾸로: 이 폰에서 만든 알람을 폰이 울리지 못하면 (배터리가 다 됨 등) 이 PC 가 대신 울림</summary>
        public bool GuardBack;
        /// <summary>기기 앱이 할 수 있는 것 (1 = 함께 지킴)</summary>
        public int Cap;
        /// <summary>기기가 맡아 둔 PC 알람 수와 그렇게 답한 때</summary>
        public int PlanCount = -1; public DateTime PlanAt;
        /// <summary>이 기기가 맡긴 알람들 (GuardBack)</summary>
        public List<PlanItem> Plan = new List<PlanItem>();
        public Dictionary<string, object> ToJson() => new Dictionary<string, object>
        {
            ["id"] = Id, ["name"] = Name, ["key"] = Key, ["down"] = Down, ["up"] = Up, ["server"] = Server,
            ["paired"] = Paired.ToString("o"), ["seen"] = LastSeen == default ? "" : LastSeen.ToString("o"),
            ["mute"] = Mute, ["share"] = Share, ["guard"] = Guard, ["back"] = GuardBack, ["cap"] = (double)Cap, ["plann"] = (double)PlanCount, ["planat"] = PlanAt == default ? "" : PlanAt.ToString("o"),
            ["plan"] = Plan.Select(x => (object)new Dictionary<string, object> { ["g"] = x.G, ["at"] = (double)x.At, ["label"] = x.Label }).ToList()
        };
        public static Device FromJson(object o) => new Device
        {
            Id = MiniJson.Str(o, "id"), Name = MiniJson.Str(o, "name") ?? "", Key = MiniJson.Str(o, "key"), Down = MiniJson.Str(o, "down"),
            Up = MiniJson.Str(o, "up"), Server = MiniJson.Str(o, "server") ?? Link.DefaultServer,
            Paired = DateTime.TryParse(MiniJson.Str(o, "paired"), null, System.Globalization.DateTimeStyles.RoundtripKind, out var p) ? p : DateTime.Now,
            LastSeen = DateTime.TryParse(MiniJson.Str(o, "seen"), null, System.Globalization.DateTimeStyles.RoundtripKind, out var s) ? s : default,
            Mute = MiniJson.Get(o, "mute") is bool m && m, Share = !(MiniJson.Get(o, "share") is bool sh) || sh,
            Guard = MiniJson.Get(o, "guard") is bool g && g, GuardBack = MiniJson.Get(o, "back") is bool gb && gb, Cap = (int)MiniJson.Num(o, 0, "cap"), PlanCount = (int)MiniJson.Num(o, -1, "plann"),
            PlanAt = DateTime.TryParse(MiniJson.Str(o, "planat"), null, System.Globalization.DateTimeStyles.RoundtripKind, out var pa) ? pa : default,
            Plan = PlanItem.From(MiniJson.Get(o, "plan"))
        };
        public byte[] KeyBytes => Link.B64(Key);
    }

    /// <summary>맡긴 알람 하나: 회차 이름표 · 울릴 순간(UTC 초) · 이름</summary>
    public sealed class PlanItem
    {
        public string G, Label = ""; public long At;
        public static List<PlanItem> From(object o) => (MiniJson.Arr(o) ?? new List<object>()).Where(x => MiniJson.Str(x, "g") != null).Take(40).Select(x => new PlanItem { G = Link.Clip(MiniJson.Str(x, "g"), 80), Label = Link.Clip(MiniJson.Str(x, "label"), 200), At = (long)Math.Max(0, Math.Min(4e9, MiniJson.Num(x, 0, "at"))) }).ToList();
    }

    public static class Link
    {
        /// <summary>밖에서 온 글: 줄바꿈 · 제어 문자를 빼고 길이를 자름</summary>
        public static string Clip(string s, int max) { s = new string((s ?? "").Select(c => char.IsControl(c) ? ' ' : c).ToArray()).Trim(); return s.Length > max ? s.Substring(0, max) : s; }
        public const string DefaultServer = "https://ntfy.sh";
        public static List<Device> Devices = new List<Device>();
        const string FileName = "devices.json";
        /// <summary>목록은 통째로 바꿔 끼움 (듣는 스레드와 화면이 함께 봐도 안전하게)</summary>
        static readonly object ListLock = new object();
        public static event Action Changed;
        /// <summary>기기에서 온 응답: (기기, 알람 id, 동작 dismiss · snooze · ringing)</summary>
        public static event Action<Device, string, string> Reply;
        /// <summary>기기(폰 시계 앱)에서 알람이 울리기 시작함: (기기, 알람 id, 이름, 시각)</summary>
        public static event Action<Device, string, string, string> RemoteRing;
        /// <summary>맡아 둔 알람이 그 기기에서 울렸음 (기기, 회차 이름표)</summary>
        public static event Action<Device, string> GuardSeen;
        static readonly HttpClient Http = new HttpClient { Timeout = Timeout.InfiniteTimeSpan };

        static Link()
        {
            // .NET Framework 는 서버마다 연결 2개가 기본이라, 기기 2대가 듣기 연결을 붙잡으면 보내기가 막힘 (끝내 시간 초과)
            System.Net.ServicePointManager.DefaultConnectionLimit = Math.Max(System.Net.ServicePointManager.DefaultConnectionLimit, 64);
            Http.DefaultRequestHeaders.UserAgent.ParseAdd("WakeMesh/" + Kit.Version);
        }

        public static void Load()
        {
            var l = Keep.Read(FileName); if (l != null) Devices = l.Where(o => MiniJson.Obj(o) != null).Select(Device.FromJson).Where(d => d.Key != null && d.Down != null).ToList();
        }

        public static void Save()
        {
            lock (ListLock) Keep.Write(FileName, Devices.Select(d => (object)d.ToJson()));
            Changed?.Invoke();
        }
        static void Put(Device d) { lock (ListLock) Devices = Devices.Concat(new[] { d }).ToList(); }
        static void Drop(Device d) { lock (ListLock) Devices = Devices.Where(x => x != d).ToList(); }

        // ── 페어링 ──
        static string Rand(int bytes) { var b = new byte[bytes]; using (var r = RandomNumberGenerator.Create()) r.GetBytes(b); return B64(b); }

        /// <summary>새 기기 자리 (QR 을 찍으면 그 기기가 이 자리를 씀). 폰이 첫 응답(hello)을 보내면 이름이 채워진다</summary>
        public static Device NewPairing()
        {
            var d = new Device { Id = Rand(6), Key = Rand(32), Down = "an-" + Rand(15), Up = "an-" + Rand(15), Server = Kit.Get("server", DefaultServer).TrimEnd('/'), Paired = Clock.Now, Name = "" };
            Put(d); Save();
            Listen(d);
            return d;
        }

        /// <summary>폰 앱이 읽는 페어링 코드</summary>
        public static string PairCode(Device d) =>
            "alarmnow://pair?v=1&s=" + Uri.EscapeDataString(d.Server) + "&k=" + d.Key + "&d=" + d.Down + "&u=" + d.Up + "&i=" + d.Id + "&n=" + Uri.EscapeDataString(Environment.MachineName);

        public static void Remove(Device d)
        {
            _ = SendSure(d, new Dictionary<string, object> { ["t"] = "unpair" }, () => true);
            StopListen(d);
            Drop(d); Save();
        }

        // ── 암호 ──
        public static string B64(byte[] b) => Convert.ToBase64String(b).TrimEnd('=').Replace('+', '-').Replace('/', '_');
        public static byte[] B64(string s) { s = (s ?? "").Replace('-', '+').Replace('_', '/'); return Convert.FromBase64String(s + new string('=', (4 - s.Length % 4) % 4)); }
        static byte[] Derive(byte[] key, string what) { using (var h = new HMACSHA256(key)) return h.ComputeHash(Encoding.ASCII.GetBytes(what)); }

        public static string Seal(string json, byte[] key)
        {
            using (var aes = Aes.Create())
            {
                aes.Key = Derive(key, "enc"); aes.GenerateIV(); aes.Mode = CipherMode.CBC; aes.Padding = PaddingMode.PKCS7;
                byte[] pt = Encoding.UTF8.GetBytes(json), ct;
                using (var e = aes.CreateEncryptor()) ct = e.TransformFinalBlock(pt, 0, pt.Length);
                byte[] body = aes.IV.Concat(ct).ToArray(), tag;
                using (var h = new HMACSHA256(Derive(key, "mac"))) tag = h.ComputeHash(Encoding.ASCII.GetBytes("an1").Concat(body).ToArray());
                return "an1." + B64(body.Concat(tag).ToArray());
            }
        }

        public static string Open(string msg, byte[] key)
        {
            if (msg == null || !msg.StartsWith("an1.")) return null;
            var all = B64(msg.Substring(4));
            if (all.Length < 16 + 16 + 32) return null;
            var body = all.Take(all.Length - 32).ToArray(); var tag = all.Skip(all.Length - 32).ToArray();
            byte[] want; using (var h = new HMACSHA256(Derive(key, "mac"))) want = h.ComputeHash(Encoding.ASCII.GetBytes("an1").Concat(body).ToArray());
            int diff = 0; for (int i = 0; i < 32; i++) diff |= want[i] ^ tag[i];
            if (diff != 0) return null;
            using (var aes = Aes.Create())
            {
                aes.Key = Derive(key, "enc"); aes.IV = body.Take(16).ToArray(); aes.Mode = CipherMode.CBC; aes.Padding = PaddingMode.PKCS7;
                using (var d = aes.CreateDecryptor()) return Encoding.UTF8.GetString(d.TransformFinalBlock(body, 16, body.Length - 16));
            }
        }

        // ── 보내기 (PC → 기기) ──
        public static async Task<bool> Send(Device d, Dictionary<string, object> msg)
        {
            msg["ts"] = (double)DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            try
            {
                using (var cts = new CancellationTokenSource(TimeSpan.FromSeconds(10)))
                using (var res = await Http.PostAsync(d.Server + "/" + d.Down, new StringContent(Seal(MiniJson.Write(msg), d.KeyBytes), Encoding.ASCII), cts.Token).ConfigureAwait(false))
                {
                    if (!res.IsSuccessStatusCode) Kit.Log($"보내기 실패: HTTP {(int)res.StatusCode}");
                    return res.IsSuccessStatusCode;
                }
            }
            catch (Exception ex) { Kit.Log($"보내기 실패: {ex.GetBaseException().Message}"); return false; }
        }

        /// <summary>갈 때까지 다시 보냄 (2초 · 4 · 8 … 40초 간격, 5분까지). want 가 false 가 되면 그만둠. 마지막까지 못 보내면 false</summary>
        public static async Task<bool> SendSure(Device d, Dictionary<string, object> msg, Func<bool> want)
        {
            int wait = 2000; var until = Clock.UtcNow.AddMinutes(5);
            while (want())
            {
                if (await Send(d, new Dictionary<string, object>(msg)).ConfigureAwait(false)) return true;
                if (Clock.UtcNow > until) return false;
                await Task.Delay(wait).ConfigureAwait(false); wait = Math.Min(40000, wait * 2);
            }
            return false;
        }

        // ── 함께 지킴: 앞으로 이레 동안 그 기기에서 울릴 알람들을 미리 맡겨 둠 ──
        static readonly Dictionary<string, (string sig, DateTime at)> SentPlan = new Dictionary<string, (string, DateTime)>();
        public static string PlanKey(Alarm a, DateTime utc) => a.Id + "@" + new DateTimeOffset(utc).ToUnixTimeSeconds() / 60;
        static void SyncPlan(Device d)
        {
            if (d.Cap < 1) return; var now = Clock.UtcNow; var l = new List<(Alarm a, DateTime at)>();
            if (d.Guard && !d.Mute)
                foreach (var a in Alarms.All)
                {
                    bool here = Ringer.TargetsOf(a).Contains(d.Id) || a.Chain > 0; if (!here) continue; var at = now;
                    for (int i = 0; i < 8; i++) { var n = a.NextUtc(at); if (n == null || n.Value > now.AddDays(7)) break; l.Add((a, n.Value)); at = n.Value; if (a.Days == 0) break; }
                }
            l = l.OrderBy(x => x.at).Take(20).ToList(); string sig = string.Join("|", l.Select(x => PlanKey(x.a, x.at) + x.a.Label));
            lock (SentPlan)
            {
                // 그대로여도 여섯 시간마다 다시 (기기 시계가 어긋난 만큼을 새로 재고, 전달되지 않은 것도 메움)
                if (SentPlan.TryGetValue(d.Id, out var old) ? old.sig == sig && now - old.at < TimeSpan.FromHours(6) && now >= old.at : sig.Length == 0 && d.PlanCount <= 0) return;
                SentPlan[d.Id] = (sig, now);
            }
            _ = SendSure(d, new Dictionary<string, object>
            {
                ["t"] = "plan", ["max"] = (double)(Ringer.MaxMinutes * 60), ["snooze"] = (double)Ringer.SnoozeMinutes, ["from"] = Environment.MachineName,
                ["list"] = l.Select(x => (object)new Dictionary<string, object> { ["g"] = PlanKey(x.a, x.at), ["at"] = (double)new DateTimeOffset(x.at).ToUnixTimeSeconds(), ["label"] = x.a.Label, ["time"] = Clock.Local(x.at).ToString("HH:mm") }).ToList()
            }, () => { lock (SentPlan) return SentPlan.TryGetValue(d.Id, out var s) && s.sig == sig; });
        }
        public static void PlanAgain(Device d) { lock (SentPlan) SentPlan.Remove(d.Id); MarkNextDirty(); }

        // ── 다음 알람을 기기에 알려 주기 (폰 앱이 'PC 다음 알람' 으로 보여 줌). 바뀔 때만 보냄 ──
        static readonly Dictionary<string, string> SentNext = new Dictionary<string, string>();
        static volatile bool _nextDirty = true;
        static DateTime _nextCheck;
        public static void MarkNextDirty() => _nextDirty = true;

        /// <summary>UI 스레드 시계에서 부름 (바뀐 것이 없으면 30초마다만 확인)</summary>
        public static void SyncNext()
        {
            var now = Clock.Now;
            if (!_nextDirty && (now - _nextCheck).TotalSeconds < 30 && now >= _nextCheck) return;
            _nextDirty = false; _nextCheck = now;
            foreach (var d in Devices.Where(x => !string.IsNullOrEmpty(x.Name)).ToList())
            {
                SyncPlan(d);
                Alarm best = null; DateTime bestAt = default; int count = 0;
                foreach (var a in Alarms.All)
                {
                    var n = a.Next(now);
                    if (n == null || !Ringer.TargetsOf(a).Contains(d.Id)) continue;
                    count++;
                    if (best == null || n.Value < bestAt) { best = a; bestAt = n.Value; }
                }
                string sig = best == null ? "none|" + count : best.Id + "@" + Alarm.Key(bestAt) + "|" + best.Label + "|" + count;
                lock (SentNext) { if (SentNext.TryGetValue(d.Id, out var old) && old == sig) continue; SentNext[d.Id] = sig; }
                _ = Send(d, new Dictionary<string, object>
                {
                    ["t"] = "next", ["at"] = best == null ? 0.0 : (double)new DateTimeOffset(Clock.Utc(bestAt)).ToUnixTimeSeconds(),
                    ["label"] = best?.Label ?? "", ["time"] = best == null ? "" : bestAt.ToString("HH:mm"), ["n"] = (double)count
                });
            }
        }

        // ── 듣기 (기기 → PC): 기기마다 ntfy JSON 스트림 하나 ──
        static readonly Dictionary<string, CancellationTokenSource> Listeners = new Dictionary<string, CancellationTokenSource>();
        public static void ListenAll() { foreach (var d in Devices.ToList()) Listen(d); }
        static void StopListen(Device d) { lock (Listeners) if (Listeners.TryGetValue(d.Id, out var c)) { c.Cancel(); Listeners.Remove(d.Id); } }

        static void Listen(Device d)
        {
            var cts = new CancellationTokenSource();
            lock (Listeners) { if (Listeners.ContainsKey(d.Id)) return; Listeners[d.Id] = cts; }
            Task.Run(async () =>
            {
                string since = DateTimeOffset.UtcNow.ToUnixTimeSeconds().ToString();
                int wait = 2000; double off = double.NaN;
                while (!cts.IsCancellationRequested)
                {
                    try
                    {
                        using (var req = new HttpRequestMessage(HttpMethod.Get, $"{d.Server}/{d.Up}/json?since={since}"))
                        using (var res = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, cts.Token).ConfigureAwait(false))
                        using (var r = new StreamReader(await res.Content.ReadAsStreamAsync().ConfigureAwait(false)))
                        {
                            res.EnsureSuccessStatusCode();
                            wait = 2000;
                            string line; var lines = new Lines(r);
                            while (!cts.IsCancellationRequested && (line = await ReadLine(lines, cts.Token).ConfigureAwait(false)) != null)
                            {
                                if (line.Length == 0) continue;
                                object ev; try { ev = MiniJson.Parse(line); } catch { continue; }
                                // 중계 서버의 시계로 얼마나 묵은 메시지인지 잼 (이 PC 와 폰의 시계가 서로 어긋나도 되게)
                                double at = MiniJson.Num(ev, 0, "time"), here = new DateTimeOffset(Clock.UtcNow).ToUnixTimeSeconds(); string kind = MiniJson.Str(ev, "event");
                                if (kind != "message") { if (at > 1e9) off = at - here; continue; }
                                since = MiniJson.Str(ev, "id") ?? since;
                                Handle(d, MiniJson.Str(ev, "message"), at > 1e9 && !double.IsNaN(off) ? Math.Max(0, here + off - at) : 0);
                            }
                        }
                    }
                    catch (OperationCanceledException) { break; }
                    catch (Exception ex) { if (wait >= 32000) Kit.Log($"기기 연결 다시 시도: {ex.GetBaseException().Message}"); }
                    try { await Task.Delay(wait, cts.Token).ConfigureAwait(false); } catch { break; }
                    wait = Math.Min(60000, wait * 2);
                }
            });
        }

        /// <summary>한 줄씩 읽되, 끝없이 긴 줄이 와도 메모리를 다 쓰지 않게 (64 KB 를 넘는 줄은 끊음)</summary>
        sealed class Lines
        {
            readonly StreamReader _r; readonly char[] _b = new char[4096]; int _i, _n; public Lines(StreamReader r) { _r = r; }
            public async Task<string> Next()
            {
                var s = new StringBuilder();
                while (true)
                {
                    if (_i >= _n) { _n = await _r.ReadAsync(_b, 0, _b.Length).ConfigureAwait(false); _i = 0; if (_n == 0) return s.Length > 0 ? s.ToString() : null; }
                    char c = _b[_i++]; if (c == '\n') return s.ToString().TrimEnd('\r'); if (s.Length >= 65536) throw new IOException("줄이 너무 김"); s.Append(c);
                }
            }
        }
        static async Task<string> ReadLine(Lines r, CancellationToken ct)
        {
            var t = r.Next();
            var done = await Task.WhenAny(t, Task.Delay(TimeSpan.FromSeconds(120), ct)).ConfigureAwait(false);
            if (done != t) { _ = t.ContinueWith(x => x.Exception, TaskContinuationOptions.OnlyOnFaulted); throw new IOException("응답 없음"); }   // keepalive(45초)도 안 오면 다시 연결
            return await t.ConfigureAwait(false);
        }

        static readonly Queue<string> SeenQ = new Queue<string>(); static readonly HashSet<string> Seen = new HashSet<string>();
        static void Handle(Device d, string sealedMsg, double age)
        {
            string json; try { json = Open(sealedMsg, d.KeyBytes); } catch { return; }
            if (json == null) return;
            lock (Seen) { if (!Seen.Add(sealedMsg)) return; SeenQ.Enqueue(sealedMsg); if (SeenQ.Count > 300) Seen.Remove(SeenQ.Dequeue()); }   // 같은 메시지를 다시 흘려보내도 두 번 듣지 않음
            object o; try { o = MiniJson.Parse(json); } catch { return; }
            string t = MiniJson.Str(o, "t");
            d.LastSeen = Clock.Now;
            int cap = (int)MiniJson.Num(o, 0, "cap"); if (cap > d.Cap) { d.Cap = Math.Min(cap, 100); PlanAgain(d); if (t != "hello") Save(); }
            if (t == "hello")
            {
                lock (SentNext) SentNext.Remove(d.Id);   // 새로 연결한 폰에도 다음 알람을 알려 줌
                d.Name = Clip(MiniJson.Str(o, "name"), 60); if (d.Name.Length == 0) d.Name = "Phone";
                Kit.Log("기기 연결됨");
                Save(); PlanAgain(d);
                return;
            }
            if (t == "bye") { Kit.Log("기기가 연결을 끊음"); StopListen(d); Drop(d); Save(); return; }
            if (t == "hi") return;      // 할 수 있는 것만 알려 줌 (cap)
            if (t == "planok") { d.PlanCount = (int)Math.Max(0, Math.Min(99, MiniJson.Num(o, 0, "n"))); d.PlanAt = Clock.Now; Save(); return; }
            if (t == "plan")
            {
                // 그 기기의 시계가 어긋난 만큼 고쳐서 기억
                double skew = MiniJson.Num(o, 0, "ts") - (new DateTimeOffset(Clock.UtcNow).ToUnixTimeSeconds() - age); if (Math.Abs(skew) < 5) skew = 0;
                var l = PlanItem.From(MiniJson.Get(o, "list")); foreach (var x in l) x.At -= (long)skew; d.Plan = l; Save(); return;
            }
            string id = Clip(MiniJson.Str(o, "id"), 120), g = Clip(MiniJson.Str(o, "g"), 80);
            if (t == "rang") { GuardSeen?.Invoke(d, g); return; }      // 그 폰은 제때 울렸음 (늦잠 사슬이라 여기서는 아직)
            if (t == "ring" || t == "guarded")
            {
                if (g.Length > 0) { GuardSeen?.Invoke(d, g); }
                if (t == "guarded") { History.Add("guard", MiniJson.Str(o, "time"), Clip(MiniJson.Str(o, "label"), 200), d.Name); return; }
                if (age > 300) { Kit.Log("기기에서 오래전에 울린 알람이라 울리지 않음"); return; }   // PC 가 자는 동안 쌓인 것
                string label = Clip(MiniJson.Str(o, "label"), 200), time = Clip(MiniJson.Str(o, "time"), 10); if (time.Length == 0) time = Clock.Now.ToString("HH:mm");
                if (age < 15) { RemoteRing?.Invoke(d, id, label, time); return; }
                // 조금 묵었으면 바로 뒤에 '끔' 이 따라오는지 보고
                lock (Ended) Ended.Remove(id); _ = Task.Delay(2500).ContinueWith(_ => { lock (Ended) if (Ended.Contains(id)) return; RemoteRing?.Invoke(d, id, label, time); }); return;
            }
            if (t == "dismiss" || t == "snooze") lock (Ended) { if (Ended.Count > 200) Ended.Clear(); Ended.Add(id); }
            Reply?.Invoke(d, id, t);
        }
        static readonly HashSet<string> Ended = new HashSet<string>();
    }
}
