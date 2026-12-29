"""Uses the app on a pretend phone: map, download a square, then search and directions with the internet off."""
import subprocess as sp,time,re,os,html
os.makedirs('o',exist_ok=True);n=0
def sh(c,t=60):
    try:return sp.run('adb '+c,shell=True,capture_output=True,timeout=t).stdout
    except sp.TimeoutExpired:print('slow',c);return b''
def shot(k):
    global n;n+=1;open(f'o/{n:02d}-{k}.png','wb').write(sh('exec-out screencap -p'))
def ui():
    sh('shell uiautomator dump /sdcard/u.xml');x=sh('exec-out cat /sdcard/u.xml').decode('utf8','ignore');o=[]
    for m in re.finditer(r'<node [^>]*>',x):
        a=dict(re.findall(r'([\w-]+)="([^"]*)"',m[0]));b=list(map(int,re.findall(r'-?\d+',a.get('bounds','0 0 0 0'))));t=html.unescape(a.get('text') or a.get('content-desc') or '')
        if t:o.append((t.strip(),(b[0]+b[2])//2,(b[1]+b[3])//2))
    if any("isn't responding" in t for t,_,_ in o):
        for t,x,y in o:
            if t=='Wait':sh(f'shell input tap {x} {y}');print('(launcher dialog closed)');time.sleep(4);return ui()
    return o
miss=0
def words():return ' | '.join(t for t,_,_ in ui())
def tap(t,part=False,tries=8):
    for _ in range(tries):
        for w,x,y in reversed(ui()):
            if w==t or part and t in w:sh(f'shell input tap {x} {y}');print('tap',w);time.sleep(2);return True
        time.sleep(2)
    global miss;miss+=1;shot('missing')
    if miss>2:
        open('o/log.txt','w').write('\n'.join(x for x in sh('logcat -d').decode('utf8','ignore').splitlines() if 'waymark' in x.lower() or 'eocod' in x)[-60000:])
        raise SystemExit('gave up')
    print('NO',t,'IN',words()[:500]);return False
P='com.ike.waymark'
print(sh('install -r app.apk',300));sh(f'shell pm grant {P} android.permission.ACCESS_FINE_LOCATION');sh(f'shell pm grant {P} android.permission.ACCESS_COARSE_LOCATION');sh(f'shell pm grant {P} android.permission.POST_NOTIFICATIONS')
for _ in range(3):sh('emu geo fix -76.3055 40.0379')
sh('shell settings put global hide_error_dialogs 1');sh('shell am force-stop com.google.android.apps.nexuslauncher');time.sleep(20);sh('logcat -c');print(sh(f'shell am start -n {P}/.MainActivity').decode());time.sleep(25)
if not sh(f'shell pidof {P}').strip():
    shot('dead');print('DEAD');print(sh('logcat -b crash -d').decode('utf8','ignore')[-9000:]);open('o/log.txt','w').write(sh('logcat -d').decode('utf8','ignore')[-400000:]);raise SystemExit
sh('emu geo fix -76.3056 40.0380');time.sleep(12);shot('map');print(words()[:400])
tap('Search here');sh('shell input text "2126%slincoln%shighway%seast%slancaster"');time.sleep(14);shot('search-online');print(words()[:600]);tap('Lancaster, PA 17602',True);time.sleep(3);tap('Directions');time.sleep(8);shot('online-route');print(words()[:500]);tap('Back');time.sleep(2);tap('Close');time.sleep(2)
tap('Downloads');shot('downloads');tap('Download a map');time.sleep(12);shot('pick');print(words()[:500]);tap('Type a state or city');sh('shell input text "lititz"');time.sleep(7);shot('type');print(words()[:300]);tap('Lititz Pennsylvania',True);time.sleep(8);shot('city');print(words()[:400]);tap('Download');
for i in range(60):
    w=words()
    if i%5==0:print(i,w[:400])
    if i==2:shot('loading')
    if 'Show' in w and 'Delete' in w:break
    time.sleep(5)
shot('done');print(words()[:500]);print(sh(f'shell run-as {P} ls -la files/maps').decode())
sh('shell cmd connectivity airplane-mode enable');time.sleep(5)
tap('Map');time.sleep(4);shot('offline-map');tap('Search here');sh('shell input text "2126%slincoln%shwy%se"');time.sleep(5);shot('offline-search');print(words()[:500])
tap('2126 Lincoln Highway East',True);time.sleep(4);shot('offline-place');tap('Directions');time.sleep(8);shot('offline-route');print(words()[:500]);tap('Start');time.sleep(6);shot('drive');print(words()[:300])
tap('End');sh('shell input keyevent 4');time.sleep(2);sh('shell input keyevent 4');tap('Downloads');tap('Delete');tap('Yes, delete it');time.sleep(3);shot('deleted');print(words()[:300]);print(sh(f'shell run-as {P} ls -la files/maps').decode())
sh('shell cmd connectivity airplane-mode disable');time.sleep(12)
tap('Download a map');time.sleep(10);shot('state');print(words()[:400]);tap('Download')
for i in range(80):
    w=words()
    if i%6==0:print(i,w[100:400])
    if i==1:shot('state-loading')
    if 'Show' in w and 'Delete' in w:break
    time.sleep(6)
shot('state-done');sh('shell cmd connectivity airplane-mode enable');time.sleep(4);tap('Map');tap('Search here');sh('shell input text "point%sstate%spark%spittsburgh"');time.sleep(5);print(words()[:500]);tap('Point State Park',True);time.sleep(5);tap('Directions');time.sleep(8);shot('state-route');print(words()[:400]);l=sh('logcat -d').decode('utf8','ignore').splitlines();open('o/log.txt','w').write('\n'.join(x for x in l if 'chromium' in x or 'waymark' in x.lower())[-60000:])
