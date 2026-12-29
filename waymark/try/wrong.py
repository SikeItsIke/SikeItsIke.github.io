"""Starts a drive on a pretend phone, then goes the opposite way."""
src=open('waymark/try/try.py').read();exec(src[:src.index("sh('logcat -c');")])
sh('logcat -c');print(sh(f'shell am start -W -n {P}/.MainActivity').decode());time.sleep(25)
at=lambda x,y,v=26:sh(f'emu geo fix {x:.6f} {y:.6f} 100 9 {v}')
at(-76.2000,40.0290,0);time.sleep(8)
tap('Search here');sh('shell input text "philadelphia%scity%shall"');time.sleep(12);print(words()[150:500]);tap('Philadelphia City Hall',True);time.sleep(3);tap('Directions');time.sleep(12);print(words()[:420]);tap('Start');time.sleep(8);shot('start');print('START',words()[40:260])
# Lincoln Highway East, driven west, away from Philadelphia
A=[(-76.2000,40.0290),(-76.2150,40.0285),(-76.2300,40.0300)]
last=''
for k in range(40):
    f=k/39*2;i=min(1,int(f));u=f-i;x=A[i][0]+(A[i+1][0]-A[i][0])*u;y=A[i][1]+(A[i+1][1]-A[i][1])*u
    at(x,y);time.sleep(1)
    if k%4==3:
        w=words()[40:230]
        if w!=last:print(k,w)
        last=w
    if k in(7,15):shot('wrong')
shot('end');print('alive',bool(sh(f'shell pidof {P}').strip()),sh('logcat -d').decode('utf8','ignore').count('FATAL EXCEPTION'))
