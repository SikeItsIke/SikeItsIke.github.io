import json,os,hashlib,datetime,sys
code,name=sys.argv[1:3]
def h(f):
    m=hashlib.sha256()
    with open(f,'rb') as r:
        while b:=r.read(1<<20): m.update(b)
    return m.hexdigest()
b='https://github.com/SikeItsIke/SikeItsIke.github.io/releases/download/waymark-maps/'
files={k:{'url':b+f'{code}.{k}'+('.gz' if gz else ''),'size':os.path.getsize(f+('.gz' if gz else '')),'full':os.path.getsize(f),'sha256':h(f+('.gz' if gz else ''))} for k,f,gz in (('tiles','tiles.pmtiles',0),('search','search.db',1),('roads','roads.bin',1))}
json.dump({'id':code,'name':name,'date':datetime.date.today().isoformat(),**files},open(f'{code}.json','w'))
