# 폰 앱 시험 (에뮬레이터만): 가짜 PC + 127.0.0.1:8123 의 가짜 중계 서버 (adb reverse).  시험 빌드(-PtestBase=http://127.0.0.1:8123)에서만 http 로 이어짐
#   python tests/phone.py <adb 시리얼 emulator-…> <시험 apk> <그림을 둘 폴더> [옛 버전 apk]
import base64, hashlib, hmac, json, os, re, subprocess, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__))); import aes; from relay import Relay
SER, APK, P = sys.argv[1:4]; OLD = sys.argv[4] if len(sys.argv) > 4 else None; assert SER.startswith('emulator-'); os.makedirs(P, exist_ok=True); PK = 'com.namulabs.alarmnow'; ok = bad = 0
def t(n, got, want=True):
    global ok, bad
    if got == want: ok += 1; print('ok  ', n, flush=True)
    else: bad += 1; print('FAIL', n, '| got', repr(got)[:400], '| want', repr(want)[:200], flush=True); shot('fail%d' % bad)
def adb(*a, b=False): r = subprocess.run(['adb', '-s', SER, *a], capture_output=True, timeout=180).stdout; return r if b else r.decode('utf-8', 'replace').strip()
sh = lambda c: adb('shell', c)
def shot(n): open(P + '/' + n + '.png', 'wb').write(adb('exec-out', 'screencap', '-p', b=True))
def until(f, n=25):
    e = time.time() + n
    while time.time() < e:
        if f(): return True
        time.sleep(.4)
    return False
front = lambda: PK in ''.join(l for l in sh('dumpsys window').splitlines() if 'mCurrentFocus' in l)
def ui(): sh('uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1'); return sh('cat /data/local/tmp/u.xml')
def tap(text, n=12):
    e = time.time() + n
    while time.time() < e:
        m = re.search(r'text="%s"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(text), ui())
        if m and front(): x = list(map(int, m.groups())); sh('input tap %d %d' % ((x[0] + x[2]) // 2, (x[1] + x[3]) // 2)); time.sleep(.8); return True
        time.sleep(.5)
    print('not seen:', text); return False
def notes(): return sh('dumpsys notification --noredact')
def ringing(): return 'channel=alarm ' in notes() and re.search(r'NotificationRecord\([^\n]*' + PK + r'[^\n]*id=7 ', notes()) is not None
R = Relay(8123); key = bytes(range(32)); b64 = lambda b: base64.urlsafe_b64encode(b).decode().rstrip('='); d64 = lambda s: base64.urlsafe_b64decode(s + '=' * (-len(s) % 4)); H = lambda k, m: hmac.new(k, m, hashlib.sha256).digest()
def seal(o): iv = os.urandom(16); body = iv + aes.seal(H(key, b'enc'), iv, json.dumps(o).encode()); return 'an1.' + b64(body + H(H(key, b'mac'), b'an1' + body))
def unseal(s): a = d64(s[4:]); return json.loads(aes.open_(H(key, b'enc'), a[:16], a[16:-32]))
def say(o, at=None, **k): o = dict({'ts': R.now()}, **o); R.push('down1', seal(o), at)
def heard(kind=None): return [m for m in (unseal(e['message']) for e in R.log.get('up1', [])) if kind in (None, m['t'])]
pnow = lambda: int(sh('date +%s')); link = lambda u='down1', n='MY-PC', s='http://127.0.0.1:8123': "alarmnow://pair?v=1&s=%s&k=%s&d=%s&u=up1&i=x&n=%s" % (s.replace(':', '%3A').replace('/', '%2F'), b64(key), u, n)
def opened(u): sh("am start -W -a android.intent.action.VIEW -d '%s' %s" % (u, PK)); time.sleep(1.5)
def prefs(f): return sh('run-as %s cat /data/user_de/0/%s/shared_prefs/%s.xml' % (PK, PK, f))

adb('uninstall', PK); adb('reverse', 'tcp:8123', 'tcp:8123'); sh('settings put global auto_time 1'); sh('locale' ) ; sh('cmd locale set-app-locales %s --locales ko-KR' % PK)
if OLD:   # 옛 버전의 알람이 그대로 이어지는지 (같은 열쇠로 서명한 것이어야 함)
    print(adb('install', '-r', OLD)[-60:])
print(adb('install', '-r', '-g', APK)[-80:]); sh('cmd locale set-app-locales %s --locales ko-KR' % PK); sh('appops set %s USE_FULL_SCREEN_INTENT allow' % PK); sh('dumpsys deviceidle whitelist +' + PK); sh('settings put system screen_off_timeout 600000')
sh('run-as %s mkdir -p shared_prefs' % PK); sh("run-as %s sh -c 'echo \"<map><boolean name=\\\"setup.done\\\" value=\\\"true\\\" /><string name=\\\"alarms\\\">[{&quot;id&quot;:&quot;old1&quot;,&quot;h&quot;:5,&quot;m&quot;:55,&quot;days&quot;:31,&quot;label&quot;:&quot;예전 알람&quot;,&quot;on&quot;:true}]</string></map>\" > shared_prefs/alarmnow.xml'" % PK)
sh("run-as %s sh -c 'echo \"<map><string name=\\\"off\\\">forever</string></map>\" > shared_prefs/x.xml'" % PK)
def first():
    # 1 웹 페이지의 링크로는 저절로 이어지지 않음
    opened(link()); x = ui(); t('asks before linking', 'MY-PC 와 연결할까요?' in x and not heard()); shot('pair'); tap('취소'); t('cancel: nothing sent', heard(), []); t('old alarm is still there', '예전 알람' in ui() or 'old1' in prefs('alarms')); opened(link()); tap('연결'); t('linked after yes', until(lambda: heard('hello')) and heard('hello')[0].get('cap'), 1)
    t('tells what it can do', until(lambda: heard('hi'))); opened(link('evil1', 'EVIL')); x = ui(); t('says which PC would be lost', 'EVIL 와 연결할까요?' in x and 'MY-PC' in x); tap('취소')
    # 2 PC 알람, 시계가 어긋나도
    n0 = pnow(); say({'t': 'ring', 'id': 'r1', 'label': '출근', 'time': '07:00', 'max': 600, 'snooze': 5, 'from': 'MY-PC', 'ts': n0 - 900}); t('rings although the PC clock is 15 minutes off', until(ringing)); time.sleep(1.5); shot('ring'); say({'t': 'ring', 'id': 'r2', 'label': '약 먹기', 'time': '07:00', 'max': 600, 'snooze': 5}); t('second alarm joins', until(lambda: '약 먹기' in ui())); shot('ring2'); t('first one still shown', '출근' in ui())
    tap('끄기'); t('both turned off', until(lambda: not ringing()) and until(lambda: {m['id'] for m in heard('dismiss')} == {'r1', 'r2'}))
    say({'t': 'ring', 'id': 'r1', 'label': '출근', 'time': '07:00', 'max': 600}); time.sleep(3); t('a late copy does not ring again', ringing(), False)
    say({'t': 'ring', 'id': 'r3', 'label': '옛것', 'time': '03:00', 'max': 600}, at=R.now() - 7200); t('a ring of two hours ago: told as missed', until(lambda: '놓친 알람' in notes(), 12) and not ringing()); say({'t': 'ring', 'id': 'r4', 'label': '꺼진 것', 'time': '03:00', 'max': 600}, at=R.now() - 7200); say({'t': 'stop', 'id': 'r4'}, at=R.now() - 7100); time.sleep(4); t('unless it was turned off', '꺼진 것' in notes(), False)
    for g in ('{"event":"message","message":"an1.AAAA"}', '[' * 60000, 'x' * 300): R.push('down1', g)
    # 3 함께 지킴
    n = R.now(); say({'t': 'plan', 'max': 600, 'snooze': 5, 'from': 'MY-PC', 'ts': n + 300, 'list': [{'g': 'a@1', 'at': n + 300 - 30, 'label': 'PC 꺼짐', 'time': '08:00'}, {'g': 'b@1', 'at': n + 300 - 30, 'label': 'PC 켜짐', 'time': '08:00'}, {'g': 'c@1', 'at': n + 300 + 9000, 'label': '나중', 'time': '10:00'}]}); t('plan taken', until(lambda: heard('planok')) and heard('planok')[-1]['n'], 3)
    say({'t': 'ring', 'id': 'b1', 'g': 'b@1', 'label': 'PC 켜짐', 'time': '08:00', 'max': 600}); until(ringing); say({'t': 'stop', 'id': 'b1', 'g': 'b@1'}); t('PC rang: done', until(lambda: not ringing())); R.down = True; sh('input keyevent 223'); t('phone rings for a silent PC, screen off and relay gone', until(ringing, 60)); R.down = False; time.sleep(1); x = ui(); t('only for that one, with the reason', 'PC 꺼짐' in x and 'PC 켜짐' not in x and 'PC 가 울리지 못해' in x); shot('standin'); t('PC is told later', until(lambda: [m['g'] for m in heard('guarded')] == ['a@1'], 40)); tap('끄기'); until(lambda: not ringing())
if os.environ.get('PART') != '2': first()
else: opened(link()); tap('연결'); until(lambda: heard('hi'))
# 4 이 폰 알람 · 다시 켠 뒤 잠금을 풀기 전
def own(l): sh("am force-stop " + PK); sh("run-as %s sh -c 'cat > /data/user_de/0/%s/shared_prefs/alarms.xml' <<'X'\n<map><string name=\"alarms\">%s</string></map>\nX" % (PK, PK, json.dumps(l, ensure_ascii=False).replace('"', '&quot;'))); sh('am start -W -n %s/.MainActivity' % PK); time.sleep(3)
def hm(sec): s = sh("date -d @%d '+%%H %%M'" % (pnow() + sec)).split(); return int(s[0]), int(s[1])
h, m = hm(70); own([dict(id='p1', h=h, m=m, days=0, label='이 폰 것', on=True, vib=True, share=True, chain=1)]); t('phone alarms are announced to the PC', until(lambda: any('이 폰 것' == y['label'] for q in heard('plan') for y in q['list']))); shot('home')
sh('locksettings set-pin 1234'); sh('reboot'); time.sleep(5); subprocess.run(['adb', '-s', SER, 'wait-for-device'], timeout=180); t('back', until(lambda: sh('getprop sys.boot_completed') == '1', 180)); t('still locked', until(lambda: 'RUNNING_LOCKED' in sh('dumpsys activity users') or 'RUNNING_LOCKED' in sh('am get-started-user-state 0'), 10)); t('rings before the first unlock', until(ringing, 90)); time.sleep(1); shot('locked'); t('no crash', 'FATAL EXCEPTION' in adb('logcat', '-d', '-b', 'crash') and PK in adb('logcat', '-d', '-b', 'crash'), False); tap('끄기', 4) or tap('Turn off', 8); t('can be turned off while locked', until(lambda: not ringing()))
sh('input keyevent 224'); sh('wm dismiss-keyguard'); time.sleep(1); sh('input text 1234'); sh('input keyevent 66'); time.sleep(2); sh('locksettings clear --old 1234'); adb('reverse', 'tcp:8123', 'tcp:8123')
t('linked again after the unlock', until(lambda: (say({'t': 'next', 'at': 0, 'label': '', 'time': ''}), R.ears.get('down1'))[1], 60))
# 5 시계가 앞으로 뜀
h, m = hm(300); own([dict(id='p2', h=h, m=m, days=127, label='뛴 시계', on=True, vib=True, share=False)]); sh('settings put global auto_time 0'); z = pnow(); sh('cmd alarm set-time %d' % ((z + 420) * 1000)); time.sleep(1)
if pnow() > z + 300:
    t('clock jumps over the alarm: it still rings', until(ringing, 20)); until(lambda: tap('끄기', 3) and not ringing(), 15); h, m = hm(600); own([dict(id='p3', h=h, m=m, days=127, label='한참 뛴 시계', on=True, vib=True, share=False)]); sh('cmd alarm set-time %d' % ((pnow() + 3600) * 1000)); t('an hour past: told as missed', until(lambda: '한참 뛴 시계' in notes(), 20) and not ringing())
else: print('skip: this image does not let the shell set the clock')
sh('settings put global auto_time 1'); sh('am start -W -n %s/.MainActivity' % PK); sh('input swipe 540 1700 540 700 400'); time.sleep(1); shot('history'); t('history card', '울림 기록' in ui())
# 6 업데이트: 확인 값이 없거나 다르면 설치하지 않음
apk = open(APK, 'rb').read()
def release(digest): R.files['/api/repos/kgy9948/WakeMesh/releases/latest'] = json.dumps({'tag_name': 'v9.9.9', 'html_url': 'x', 'body': 'new', 'assets': [{'name': 'WakeMesh-9.9.9.apk', 'size': len(apk), 'browser_download_url': 'http://127.0.0.1:8123/files/v9.9.9/WakeMesh-9.9.9.apk', **({'digest': digest} if digest else {})}]}).encode(); R.files['/files/v9.9.9/WakeMesh-9.9.9.apk'] = apk
sh('appops set %s REQUEST_INSTALL_PACKAGES allow' % PK)
for name, dg, want in (('no', None, '확인할 수 없어'), ('wrong', 'sha256:' + '0' * 64, '달라 지웠습니다'), ('right', 'sha256:' + hashlib.sha256(apk).hexdigest(), None)):
    release(dg); sh('run-as %s rm -f shared_prefs/update.xml' % PK); sh('am force-stop ' + PK); sh('am start -W -n %s/.MainActivity' % PK); time.sleep(3); tap('받아서 설치', 20)
    if want: t('update with %s checksum is refused' % name, until(lambda: want in ui(), 20) and front()); shot('upd-' + name)
    else: t('right checksum: the installer opens', until(lambda: 'packageinstaller' in sh('dumpsys window | grep mCurrentFocus'), 30)); sh('input keyevent 4')
# 7 영어 · 밝게 · 큰 글자
R.files.clear(); sh('cmd locale set-app-locales %s --locales en-US' % PK); sh('cmd uimode night no'); sh('settings put system font_scale 1.3'); own([dict(id='p1', h=7, m=0, days=31, label='Work', on=True, vib=True, share=True, chain=3), dict(id='p4', h=9, m=30, days=0, label='Dentist', date='2027-12-15', on=True, vib=True, share=True)])
for i in range(6): time.sleep(1); shot('en%d' % i); sh('input swipe 540 1900 540 500 400')
x = ui(); sh('settings put system font_scale 1.0'); own([dict(id='p1', h=7, m=0, days=31, label='Work', on=True, vib=True, share=True)]); tap('Add alarm'); time.sleep(1); shot('editor'); x = ui(); t('no Korean in the English app', re.findall(r'text="([^"]*[가-힣][^"]*)"', x), [])
print(ok, 'ok,', bad, 'failed'); sys.exit(bad > 0)
