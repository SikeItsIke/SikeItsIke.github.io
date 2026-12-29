"""Installs the older signed app and lets it update itself from GitHub."""
import sys;sys.argv=['x']
src=open('waymark/try/try.py').read();exec(src[:src.index("P='com.ike.waymark'")])
P='com.ike.waymark';v=lambda:sh(f'shell dumpsys package {P} | grep versionName').decode().strip()
print(sh('install -r old.apk',300));print(v())
for p in('ACCESS_FINE_LOCATION','ACCESS_COARSE_LOCATION','POST_NOTIFICATIONS'):sh(f'shell pm grant {P} android.permission.{p}')
sh(f'shell appops set {P} REQUEST_INSTALL_PACKAGES allow');sh('shell settings put global hide_error_dialogs 1');time.sleep(20)
sh('logcat -c');print(sh(f'shell am start -W -n {P}/.MainActivity').decode())
for i in range(14):
    time.sleep(6);w=words();print(i,time.strftime('%X'),v(),'pid',sh(f'shell pidof {P}').decode().strip(),w[:260])
    if i<4:shot('update')
    for t in('Update','Install'):
        if t in [a for a,_,_ in ui()]:tap(t)
    if '1.1' in v():break
time.sleep(8);print(sh('logcat -d').decode('utf8','ignore').count('FATAL EXCEPTION'));print('\n'.join(x[:230] for x in sh('logcat -d').decode('utf8','ignore').splitlines() if 'waymark' in x.lower() and any(k in x for k in('ActivityTaskManager','ActivityManager','AndroidRuntime','PackageInstaller','PackageManager')))[-7000:]);print(sh(f'shell am start -n {P}/.MainActivity').decode());time.sleep(20);tap('Settings');shot('after');print(v(),words()[:300])
