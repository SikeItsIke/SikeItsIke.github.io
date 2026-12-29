"""Installs the older signed app and lets it update itself from GitHub."""
import sys;sys.argv=['x']
src=open('waymark/try/try.py').read();exec(src[:src.index("P='com.ike.waymark'")])
P='com.ike.waymark';v=lambda:sh(f'shell dumpsys package {P} | grep versionName').decode().strip()
print(sh('install -r old.apk',300));print(v())
for p in('ACCESS_FINE_LOCATION','ACCESS_COARSE_LOCATION','POST_NOTIFICATIONS'):sh(f'shell pm grant {P} android.permission.{p}')
sh(f'shell appops set {P} REQUEST_INSTALL_PACKAGES allow');sh('shell settings put global hide_error_dialogs 1');time.sleep(20)
sh(f'shell am start -n {P}/.MainActivity')
for i in range(14):
    time.sleep(6);w=words();print(i,v(),w[:260])
    if i<4:shot('update')
    for t in('Update','Install'):
        if t in [a for a,_,_ in ui()]:tap(t)
    if '1.1' in v():break
time.sleep(5);sh(f'shell am start -n {P}/.MainActivity');time.sleep(20);tap('Settings');shot('after');print(v(),words()[:300])
