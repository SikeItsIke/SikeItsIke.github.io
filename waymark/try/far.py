"""Cross-country directions and the natural voice on a pretend phone."""
src=open('waymark/try/try.py').read();exec(src[:src.index("sh('logcat -c');")])
sh('shell svc wifi enable');sh('logcat -c');print(sh(f'shell am start -W -n {P}/.MainActivity').decode());time.sleep(25)
if not sh(f'shell pidof {P}').strip():print('DEAD',sh('logcat -b crash -d').decode('utf8','ignore')[-6000:]);l=sh('logcat -d').decode('utf8','ignore').splitlines();print(len(l),'\n'.join(x[:260] for x in l if P in x or 'FATAL' in x or 'dlopen' in x or 'DEBUG' in x)[-9000:]);raise SystemExit
sh('emu geo fix -76.3056 40.0380');time.sleep(8);shot('map')
tap('Search here');sh('shell input text "seattle%swashington"');time.sleep(12);print(words()[:500]);tap('Seattle Washington 2,',True);time.sleep(3);tap('Directions');time.sleep(15);shot('seattle');print(words()[:600])
tap('Walk');time.sleep(10);print('WALK',words()[150:420]);tap('Drive');time.sleep(10)
tap('Back');time.sleep(2);tap('Close');tap('Settings');print(words()[:500])
if 'Get the natural voice' in words():tap('Get the natural voice',True)
for i in range(50):
    w=words()
    if i%5==0:print(i,w[100:330])
    if 'Bella' in w:break
    time.sleep(5)
shot('voices');log=lambda:[x[-150:] for x in sh('logcat -d').decode('utf8','ignore').splitlines() if ' waymark ' in x or 'FATAL' in x or 'sherpa' in x]
tap('Michael',True);time.sleep(45);print('\n'.join(log()[-12:]));print(sh(f'shell dumpsys media.audio_flinger | grep -i -A2 waymark').decode()[:300]);print(sh('shell dumpsys audio | grep -i "uid.*USAGE_ASSISTANCE_NAVIGATION" ').decode()[-600:])
tap('Map');tap('Search here');sh('shell input text "2126%slincoln%shighway%seast%slancaster"');time.sleep(14);tap('Lancaster, PA 17602',True);time.sleep(3);tap('Directions');time.sleep(12);shot('choices');print(words()[:500]);tap('Start');time.sleep(70);shot('drive');print('\n'.join(log()[-14:]));print(sh(f'shell dumpsys meminfo {P} | grep TOTAL').decode()[:200])
print('alive',bool(sh(f'shell pidof {P}').strip()));open('o/log.txt','w').write(sh('logcat -d').decode('utf8','ignore')[-300000:])
