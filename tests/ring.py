# 울림 시험 (보이지 않는 데스크톱, 소리 없음): 가짜 폰 + 127.0.0.1 의 가짜 중계 서버
#   python tests/ring.py <포터블 폴더의 사본> <그림을 둘 폴더> [en]      (pip: pillow)
import atexit, base64, datetime, hashlib, hmac, json, os, subprocess, sys, time
A, P = map(os.path.abspath, sys.argv[1:3]); EN = 'en' in sys.argv[3:]; D = A + '/data'; SND = A + '/sound.txt'; os.makedirs(P, exist_ok=True); os.makedirs(D, exist_ok=True)
os.environ.update(WAKEMESH_TEST_SOUND=SND, NOWKIT_AUTOSTART_SIM='1', NAMULABS_CMD_TEST='ring')      # 진짜 WakeMesh · 소리 · 자동 시작과 섞이지 않게
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__))); from gui import App, u; from relay import Relay
import aes
T = lambda ko, en: en if EN else ko; ok = bad = 0
def t(n, got, want=True):
    global ok, bad
    if got == want: ok += 1
    else: bad += 1; print('FAIL', n, '| got', repr(got)[:500], '| want', repr(want)[:200])
R = Relay(); key = bytes(range(32)); b64 = lambda b: base64.urlsafe_b64encode(b).decode().rstrip('='); d64 = lambda s: base64.urlsafe_b64decode(s + '=' * (-len(s) % 4)); H = lambda k, m: hmac.new(k, m, hashlib.sha256).digest()
def seal(o):
    iv = os.urandom(16); body = iv + aes.seal(H(key, b'enc'), iv, json.dumps(o).encode()); return 'an1.' + b64(body + H(H(key, b'mac'), b'an1' + body))
def unseal(s):
    a = d64(s[4:]); body, tag = a[:-32], a[-32:]; assert hmac.compare_digest(tag, H(H(key, b'mac'), b'an1' + body)); return json.loads(aes.open_(H(key, b'enc'), body[:16], body[16:]))
def say(o, at=None): o.setdefault('ts', int(time.time())); R.push('up1', seal(o), at)
def heard(kind=None): return [m for m in (unseal(e['message']) for e in R.log.get('down1', [])) if kind in (None, m['t'])]
def until(f, n=25):
    e = time.time() + n
    while time.time() < e:
        if f(): return True
        time.sleep(.1)
    return False
def sound(): return open(SND, encoding='utf-8', errors='replace').read().split('\n') if os.path.exists(SND) else []
def on(): return sum(x.startswith('on ') for x in sound()) - sum(x.startswith('off') for x in sound())
def rd(f):
    for _ in range(20):
        try: return json.load(open(D + '/' + f, encoding='utf-8'))
        except (OSError, ValueError): time.sleep(.05)
    return []
utc = lambda s=0: (datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=s)).strftime('%Y-%m-%dT%H:%M:%S.0000000Z')
def quick(i, sec, label, **k): return dict(id=i, h=1, m=1, days=0, label=label, on=True, targets='all', fired='', at=utc(sec), temp=True, skip='', **k)
live = []; atexit.register(lambda: [p.kill() for p in live if p.poll() is None])
def start(alarms=None, **settings):
    for p in live:
        if p.poll() is None: p.kill(); p.wait(5)
    if alarms is not None: json.dump(alarms, open(D + '/alarms.json', 'w', encoding='utf-8'))
    s = rd('settings.json') or {}; s.update({} if alarms is None else {'ring.now': None}); s.update({'server': 'http://127.0.0.1:%d' % R.port, 'lang': T('ko', 'en'), 'theme': 'dark' if EN else 'light', 'boot.anim': False, 'setup.done': True, 'update.auto': False, 'tray.told': True}); s.update(settings); json.dump({k: v for k, v in s.items() if v is not None}, open(D + '/settings.json', 'w', encoding='utf-8')); open(SND, 'w').close()
    a = App(A + '/WakeMesh.exe', A); live.append(a.p); return a
def ringwin(a): return next((w for w in a.tops() if any(a.text(c) == T('끄기', 'Dismiss') for c in a.kids(w))), None)
def win(a): until(lambda: ringwin(a), 8); return ringwin(a)
def cli(*a): p = subprocess.run([A + '/WakeMesh.exe', *a, '--json'], capture_output=True, stdin=subprocess.DEVNULL); return p.returncode, json.loads(p.stdout.decode('utf-8').strip().splitlines()[-1]) if p.stdout.strip() else None
for f in os.listdir(D):
    if f.endswith(('.json', '.bak', '.broken', '.txt')): os.remove(D + '/' + f)
json.dump([dict(id='ph1', name='Phone', key=b64(key), down='down1', up='up1', server='http://127.0.0.1:%d' % R.port, paired=utc(), seen='', mute=False, share=True, guard=True, back=True)], open(D + '/devices.json', 'w'))
Z = 24 * 3600

# 1 함께 지킴: 할 수 있다고 하면 목록을 맡김
a = start([quick('a1', 22, '둘 중 하나'), quick('a2', 22, '둘 중 둘'), quick('b1', 3600 * 5, '나중')]); t('starts', until(lambda: a.tops(), 40)); t('old phone gets no plan', until(lambda: heard('next')) and not heard('plan')); say({'t': 'hi', 'cap': 1})
t('plan handed over', until(lambda: heard('plan'))); pl = heard('plan')[-1]['list']; t('plan has all three', [x['label'] for x in pl], ['둘 중 하나', '둘 중 둘', '나중']); say({'t': 'planok', 'n': 3}); t('phone confirmed', until(lambda: rd('devices.json')[0].get('plann') == 3))
# 2 겹친 알람 + 보내기가 잠깐 안 될 때
R.down = True; t('rings on the PC', until(lambda: on() == 1, 40)); time.sleep(3); R.down = False; t('both reach the phone although the relay was down', until(lambda: len(heard('ring')) >= 2)); rg = heard('ring'); t('same name tags as in the plan', sorted(m['g'] for m in rg), sorted(x['g'] for x in pl[:2]))
w = win(a); t('one window for both', w is not None and all(any(n in a.text(c) for c in a.kids(w)) for n in ('둘 중 하나', '둘 중 둘'))); a.shot(w, P + '/ring2.png'); t('one sound', on(), 1)
say({'t': 'dismiss', 'id': rg[1]['id']}); t('phone turns both off', until(lambda: on() == 0 and not ringwin(a))); t('stop sent for both', until(lambda: {m['id'] for m in heard('stop')} == {m['id'] for m in rg})); t('history', until(lambda: [(x['what'], x['by']) for x in rd('history.json')] == [('off', 'Phone')] * 2)); t('timers gone from the list', [x['id'] for x in rd('alarms.json')], ['b1'])
# 3 폰에서 시작한 것 · 묵은 것 · 다시 보낸 것 · 깨진 것
n = len(sound()); say({'t': 'ring', 'id': 'old1', 'label': '오래된 것', 'time': '03:00'}, at=R.now() - 1200); time.sleep(4); t('ringing of 20 minutes ago is not repeated', on(), 0)
say({'t': 'ring', 'id': 'ph7', 'label': '폰 알람', 'time': '07:00'}, at=R.now() - 60); say({'t': 'dismiss', 'id': 'ph7'}, at=R.now() - 50); time.sleep(4); t('already turned off there', on(), 0)
for x in ('{"event":"message","message":"an1.' + 'A' * 300 + '"}', '[' * 60000, 'x' * 200, ''): R.push('up1', x)
m = {'t': 'ring', 'id': 'ph8', 'label': '폰 알람', 'time': '07:00'}; s8 = seal(dict(m, ts=int(time.time()))); R.push('up1', s8); t('phone alarm rings here', until(lambda: on() == 1)); w = win(a); x = [c for c in a.kids(w) if a.text(c) == T('끄기', 'Dismiss')][0]
time.sleep(1.2); a.click(x); t('turned off with the mouse', until(lambda: on() == 0)); t('phone is told', until(lambda: any(m['id'] == 'ph8' for m in heard('stop')))); R.push('up1', s8); time.sleep(3); t('the same message again does nothing', on(), 0)
# 4 거꾸로 지킴
now = int(time.time()); say({'t': 'plan', 'cap': 1, 'list': [{'g': 'p-x@1', 'at': now - 70, 'label': '폰이 꺼짐'}, {'g': 'p-y@1', 'at': now - 70, 'label': '폰이 울림'}]}); say({'t': 'rang', 'g': 'p-y@1'}); t('PC rings for a dead phone', until(lambda: on() == 1, 20)); w = win(a); tx = ' '.join(a.text(c) for c in a.kids(w)); t('says why, and only for that one', '폰이 꺼짐' in tx and '폰이 울림' not in tx); a.shot(w, P + '/standin.png')
# 5 울리는 중에 앱이 죽음
a.p.kill(); time.sleep(.5); a = start([quick('c1', 7, '죽어도')]); t('rings', until(lambda: on() == 1, 40)); time.sleep(.5); a = start(); t('rings again after a crash', until(lambda: on() == 1, 30)); w = win(a); t('same alarm', any('죽어도' in a.text(c) for c in a.kids(w))); c, o = cli('stop'); t('command line stops it', (c, until(lambda: on() == 0)), (0, True)); a = start(); time.sleep(4); t('and not a third time', on(), 0)
# 6 놓친 알람
hm = datetime.datetime.now() - datetime.timedelta(minutes=40); a = start([dict(id='d1', h=hm.hour, m=hm.minute, days=127, label='놓친 것', on=True, targets='', fired='', at='', temp=False, skip='')], alive=utc(-7200)); front = u.GetForegroundWindow()
t('missed alarm is told', until(lambda: len(a.tops()) == 2, 30)); w = [x for x in a.tops() if a.rect(x)[2] < 600]; t('in a small window', len(w), 1); a.shot(w[0], P + '/missed.png'); big = [x for x in a.tops() if a.rect(x)[2] >= 600]; a.shot(big[0], P + '/alarms.png'); t('no sound', on(), 0); t('in the history', rd('history.json')[-1]['what'], 'missed'); a = start(); t('told again until confirmed', until(lambda: len(a.tops()) == 2, 30)); w = [x for x in a.tops() if a.rect(x)[2] < 600]; a.click([c for c in a.kids(w[0]) if a.text(c) == T('확인', 'OK')][0]); time.sleep(1); t('confirmed', rd('history.json')[-1]['new'], False)
# 7 명령줄
day = (datetime.date.today() + datetime.timedelta(days=3)).isoformat(); c, o = cli('add', '07:30', '치과', '--date', day, '--chain', '5'); t('add with a date', (c, o['at'][:16]), (0, day + 'T07:30')); t('the window knows', until(lambda: any(x['label'] == '치과' and x['chain'] == 5 for x in rd('alarms.json')))); t('bad date', cli('add', '07:30', 'x', '--date', '2027-02-30')[0], 2); t('past', cli('add', '00:00', 'x', '--date', '2020-01-01')[0], 1); t('days off', cli('off', day)[1]['list'][0]['from'], day); t('days off removed', cli('off', 'remove', day)[1]['list'], []); t('log', cli('log')[0], 0)
# 8 늦잠 사슬: 처음에는 PC 만, 1분 뒤 모두
k = len(heard('ring')); q = quick('e1', 6, '사슬', chain=1); q['targets'] = 'pc'; a = start([q], **{'ring.fade': 60}); t('chain: PC first', until(lambda: on() == 1, 40)); time.sleep(5); t('phone still silent', len(heard('ring')), k); t('everybody after a minute', until(lambda: len(heard('ring')) == k + 1, 75)); t('at full volume', until(lambda: 'full' in ''.join(sound()), 5)); w = win(a); time.sleep(.5); a.shot(w, P + '/chain.png')
x = [c for c in a.kids(w) if a.text(c).startswith(T('5분 뒤', 'Again in'))]; a.click(x[0]) if x else None; t('snooze keeps the chain', until(lambda: [(y['chain'], y['of']) for y in rd('alarms.json')] == [(1, 'e1')])); t('no secrets or names in the log', not any(z in open(D + '/log.txt', encoding='utf-8').read() for z in ('사슬', '치과', '둘 중', b64(key), 'down1')))
for p in live:
    if p.poll() is None: p.kill()
print(ok, 'ok,', bad, 'failed'); sys.exit(bad > 0)
