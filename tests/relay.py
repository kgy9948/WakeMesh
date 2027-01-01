# 시험용 중계 서버 (ntfy 의 쓰는 부분만): 127.0.0.1 에서만. POST /토픽 · GET /토픽/json?since=&poll=1.  shift 로 서버 시계를 어긋나게, down 으로 끊긴 척
import http.server, json, queue, threading, time, urllib.parse
class Relay:
    def __init__(s, port=0):
        s.log, s.ears, s.lock, s.down, s.shift, s.posts, s.files = {}, {}, threading.Lock(), False, 0, 0, {}; R = s      # files: 주소 → 내용 (업데이트 시험)
        class H(http.server.BaseHTTPRequestHandler):
            protocol_version = 'HTTP/1.0'
            def log_message(h, *a): pass
            def do_POST(h):
                R.posts += 1
                if R.down: h.send_response(503); h.end_headers(); return
                b = h.rfile.read(int(h.headers['Content-Length'])).decode(); R.push(h.path.strip('/'), b); h.send_response(200); h.end_headers(); h.wfile.write(b'{}')
            def do_GET(h):
                u = urllib.parse.urlparse(h.path); q = urllib.parse.parse_qs(u.query); t = u.path.strip('/').split('/')[0]; since = q.get('since', [''])[0]
                if u.path in R.files: b = R.files[u.path]; h.send_response(200); h.send_header('Content-Length', str(len(b))); h.end_headers(); h.wfile.write(b); return
                if u.path.startswith(('/api/', '/files/', '/releases.json')): h.send_response(404); h.end_headers(); return
                if R.down: h.send_response(503); h.end_headers(); return
                h.send_response(200); h.end_headers(); w = lambda o: (h.wfile.write((json.dumps(o) + '\n').encode()), h.wfile.flush()); me = queue.Queue()
                with R.lock:
                    old = R.log.get(t, []); k = next((i + 1 for i, e in enumerate(old) if e['id'] == since), None); old = old[k:] if k is not None else [e for e in old if not since.isdigit() or e['time'] >= int(since)]; R.ears.setdefault(t, []).append(me)
                try:
                    if 'poll' not in q: w({'id': 'o', 'time': R.now(), 'event': 'open', 'topic': t})
                    for e in list(old): w(e)
                    while 'poll' not in q and not R.down:
                        try: w(me.get(timeout=1))
                        except queue.Empty: pass
                        if int(time.time()) % 20 == 0: w({'id': 'k', 'time': R.now(), 'event': 'keepalive', 'topic': t})
                except OSError: pass
                finally: R.ears[t].remove(me)
        s.srv = http.server.ThreadingHTTPServer(('127.0.0.1', port), H); s.srv.daemon_threads = True; s.port = s.srv.server_port; threading.Thread(target=s.srv.serve_forever, daemon=True).start()
    def now(s): return int(time.time() + s.shift)
    def push(s, topic, msg, at=None):
        with s.lock:
            e = {'id': 'm%d' % sum(map(len, s.log.values())), 'time': at or s.now(), 'event': 'message', 'topic': topic, 'message': msg}; s.log.setdefault(topic, []).append(e)
            for q in s.ears.get(topic, []): q.put(e)
