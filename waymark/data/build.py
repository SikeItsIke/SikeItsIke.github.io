"""Packs OpenStreetMap roads and places plus US Census address ranges for one state into
roads.bin (for directions) and search.db (for search). Usage: build.py state.osm.pbf tiger_dir out_dir "Pennsylvania" pa"""
import sys, os, re, glob, math, struct, sqlite3, time, zipfile, io, json
from array import array
from collections import defaultdict, Counter
import numpy as np, osmium, shapefile
from scipy.spatial import cKDTree
PBF, TIGER, OUT, STATE, CODE = sys.argv[1:6]
T0 = time.time()
def log(*a): print(f'[{time.time()-T0:6.0f}s]', *a, flush=True)

CLS = dict(motorway=1, motorway_link=2, trunk=3, trunk_link=4, primary=5, primary_link=6, secondary=7, secondary_link=8, tertiary=9,
           tertiary_link=10, unclassified=11, residential=12, living_street=13, service=14, road=11, pedestrian=20, footway=21, path=22, cycleway=23, steps=24, track=25, bridleway=22)
MPH = {1:65, 2:40, 3:55, 4:35, 5:45, 6:30, 7:42, 8:28, 9:38, 10:25, 11:35, 12:25, 13:10, 14:12}
FACT = {1:.98, 2:.9, 3:.93, 4:.9, 5:.86, 6:.85, 7:.86, 8:.85, 9:.85, 10:.85, 11:.82, 12:.8, 13:.9, 14:.9}
NO = {'no', 'private', 'agricultural', 'forestry', 'emergency', 'delivery', 'permit', 'military'}
CARF, CARB, FOOT, TOLL, ROUND, DEST, BIKE, UNPAVED = 1, 2, 4, 8, 16, 32, 64, 128
def mph(v):
    m = re.match(r'\s*(\d+)\s*(mph)?', v or '')
    if not m: return None
    n = int(m[1]); n = n if m[2] else n/1.609
    return n if 3 < n < 90 else None

# ---------- read the state
refs, xs, ys, off = array('q'), array('i'), array('i'), array('q', [0])
W = []; wayid = {}; names = {'': 0}; exits = {}; signals = {}; restr = []
places = []; pois = []; addrs = []; named = []
def nid(s): return names.setdefault(s, len(names))
KEYS = ('amenity', 'shop', 'tourism', 'leisure', 'healthcare', 'historic', 'office', 'craft', 'aeroway', 'railway', 'natural', 'man_made', 'landuse', 'club', 'sport', 'public_transport')
SKIP = {'parking_space', 'bench', 'waste_basket', 'yes', 'no', 'residential', 'farmland', 'grass', 'meadow', 'forest', 'level_crossing', 'crossing', 'switch', 'rail', 'abandoned', 'razed', 'tree', 'water', 'wood', 'wetland', 'taxiway', 'runway', 'signal', 'platform', 'stop_position'}
SAY = dict(fuel='gas station', fast_food='fast food', place_of_worship='church', doctors='doctor', pharmacy='pharmacy', convenience='convenience store', supermarket='grocery store supermarket', atm='atm', bank='bank',
           car_repair='car repair mechanic', hairdresser='hair salon', school='school', hospital='hospital', cafe='cafe coffee', restaurant='restaurant', hotel='hotel', motel='motel', charging_station='charging station', post_office='post office',
           library='library', police='police', fire_station='fire station', park='park', aerodrome='airport', station='train station', peak='mountain', doityourself='hardware store', hardware='hardware store', department_store='department store', camp_site='campground', cinema='movie theater', parking='parking', townhall='township building')
MAIN = {'hospital':5, 'aerodrome':5, 'university':5, 'college':4, 'theme_park':6, 'stadium':5, 'mall':5, 'zoo':5, 'museum':4, 'supermarket':3, 'station':3, 'park':3, 'attraction':4, 'department_store':3, 'school':2, 'hotel':3, 'peak':2, 'golf_course':3, 'library':3}
def poi(t, x, y, area=0):
    n = t.get('name') or t.get('brand')
    for k in KEYS:
        v = t.get(k)
        if v and v not in SKIP: break
    else: return
    if not n:
        if v in ('fuel', 'toilets', 'atm', 'charging_station', 'post_office', 'police'): n = SAY.get(v, v.replace('_', ' ')).capitalize()
        else: return
    st = (t.get('addr:housenumber', '') + ' ' + t.get('addr:street', '')).strip()
    pois.append((n, SAY.get(v, v.replace('_', ' ')), t.get('brand', ''), t.get('cuisine', '').replace(';', ' ').replace('_', ' '), st, t.get('addr:city', ''), x, y, MAIN.get(v, 1) + (1 if t.get('wikidata') else 0), t.get('phone') or t.get('contact:phone') or '', t.get('opening_hours', '')))
def addr(t, x, y):
    h, s = t.get('addr:housenumber'), t.get('addr:street')
    if h and s: addrs.append((h, s, t.get('addr:city', ''), t.get('addr:postcode', '')[:5], x, y))

log('reading', PBF)
for o in osmium.FileProcessor(PBF).with_locations():
    if o.is_node():
        t = o.tags
        if not len(t): continue
        x, y = o.location.lon, o.location.lat
        h = t.get('highway')
        if h == 'traffic_signals': signals[o.id] = 9
        elif h == 'stop': signals[o.id] = 4
        elif h == 'motorway_junction' and t.get('ref'): exits[o.id] = t['ref']
        if t.get('place') and t.get('name'): places.append((t['name'], t['place'], x, y, int(re.sub(r'\D', '', t.get('population', '')) or 0)))
        addr(t, x, y); poi(t, x, y)
    elif o.is_way():
        t = o.tags
        if not len(t): continue
        h = t.get('highway')
        c = CLS.get(h) if h else None
        if c and t.get('area') != 'yes' and t.get('footway') not in ('sidewalk', 'crossing') and not (h == 'service' and t.get('service') in ('driveway', 'parking_aisle', 'drive-through')):
            acc = t.get('access'); mv = t.get('motor_vehicle') or t.get('vehicle') or acc; ft = t.get('foot') or acc; bk = t.get('bicycle') or acc
            f = 0; ow = t.get('oneway'); rnd = t.get('junction') in ('roundabout', 'circular')
            fwd = ow not in ('-1', 'reverse'); bwd = not (ow in ('yes', '1', 'true') or rnd or (c == 1 and ow != 'no'))
            if c < 20 and mv not in NO: f |= (CARF if fwd else 0) | (CARB if bwd else 0)
            if c not in (1, 2) and ft not in NO: f |= FOOT
            if c not in (1, 2, 24) and bk not in NO and not (c in (20, 21) and bk not in ('yes', 'designated')): f |= BIKE
            if t.get('toll') == 'yes' or t.get('toll:hgv') == 'yes' and c == 1 and t.get('toll') != 'no': f |= TOLL
            if rnd: f |= ROUND
            if mv in ('destination', 'customers'): f |= DEST
            if t.get('surface') in ('unpaved', 'gravel', 'dirt', 'ground', 'grass', 'compacted', 'fine_gravel'): f |= UNPAVED
            if f & (CARF | CARB | FOOT | BIKE):
                try: pts = [(n.ref, round(n.lon*1e6), round(n.lat*1e6)) for n in o.nodes if n.location.valid()]
                except osmium.InvalidLocationError: pts = []
                if len(pts) > 1:
                    nm, rf = t.get('name', ''), t.get('ref', '').replace(';', ' / ')
                    if c in (2, 4, 6, 8, 10) and not nm:
                        d = '; '.join(x for x in (t.get('destination:ref', ''), t.get('destination', '')) if x)
                        nm = '>' + '|'.join((t.get('junction:ref', ''), ', '.join(p.strip() for p in d.split(';')[:3] if p.strip())))
                        rf = ''
                    s = mph(t.get('maxspeed'))
                    if c < 20: v = (s or MPH[c]*(0.7 if f & UNPAVED else 1)) * FACT[c]
                    else: v = 3
                    wayid[o.id] = len(W); W.append((c, f, max(2, min(254, round(v*1.609*2))), nid(nm + ('\t' + rf if rf else ''))))
                    for r, x, y in pts: refs.append(r); xs.append(x); ys.append(y)
                    off.append(len(refs))
                    if nm and nm[0] != '>' and c < 20: m = pts[len(pts)//2]; named.append((nm, m[1]/1e6, m[2]/1e6))
                    if c in (1, 3, 5) and rf: m = pts[len(pts)//2]; named.append((rf, m[1]/1e6, m[2]/1e6))
        if (t.get('addr:housenumber') or t.get('name') or t.get('amenity') or t.get('brand')) and not h:
            p = [(n.lon, n.lat) for n in o.nodes if n.location.valid()]
            if p:
                x, y = sum(a for a, _ in p)/len(p), sum(b for _, b in p)/len(p); addr(t, x, y); poi(t, x, y)
    else:
        t = o.tags
        k = t.get('restriction')
        if t.get('type') == 'restriction' and k and (k.startswith('no_') or k.startswith('only_')) and not t.get('except', '').count('motorcar'):
            fr = [m.ref for m in o.members if m.role == 'from' and m.type == 'w']; via = [m.ref for m in o.members if m.role == 'via' and m.type == 'n']; to = [m.ref for m in o.members if m.role == 'to' and m.type == 'w']
            if fr and to and len(via) == 1: restr.append((fr[0], via[0], to[0], k[0] == 'o'))
log(len(W), 'ways', len(refs), 'points', len(addrs), 'addresses', len(pois), 'places of interest', len(places), 'towns', len(restr), 'turn rules')

# ---------- road network
R = np.frombuffer(refs, dtype=np.int64); X = np.frombuffer(xs, dtype=np.int32); Y = np.frombuffer(ys, dtype=np.int32); OFF = np.frombuffer(off, dtype=np.int64)
u, inv, cnt = np.unique(R, return_inverse=True, return_counts=True)
cut = cnt[inv] > 1; cut[OFF[:-1]] = True; cut[OFF[1:]-1] = True
nodeOf = np.full(len(u), -1, np.int64); isn = np.zeros(len(u), bool); isn[inv[cut]] = True
nodeOf[isn] = np.arange(isn.sum()); N = int(isn.sum())
nx = np.zeros(N, np.int32); ny = np.zeros(N, np.int32); sel = np.nonzero(cut)[0]; nn = nodeOf[inv[sel]]; nx[nn] = X[sel]; ny[nn] = Y[sel]
sig = np.zeros(len(u), np.uint8)
for k, v in signals.items():
    i = np.searchsorted(u, k)
    if i < len(u) and u[i] == k: sig[i] = v
exn = {}
for k, v in exits.items():
    i = np.searchsorted(u, k)
    if i < len(u) and u[i] == k and nodeOf[i] >= 0: exn[int(nodeOf[i])] = v
cosl = np.cos(np.radians(Y/1e6)); dx = np.diff(X)*cosl[1:]*0.11132; dy = np.diff(Y)*0.11132; seg = np.append(np.hypot(dx, dy), 0)
cum = np.concatenate([[0], np.cumsum(seg)])
S = sig[inv]; cs = np.concatenate([[0], np.cumsum(S.astype(np.int64))])
def zz(v): return (v << 1) ^ (v >> 31)
geom = bytearray(); E = []; wedges = defaultdict(list); CELL = 0.01; grid = defaultdict(list)
def vi(v):
    while v > 127: geom.append(v & 127 | 128); v >>= 7
    geom.append(v)
XL, YL, INV, CUT = X.tolist(), Y.tolist(), inv.tolist(), cut.tolist()
nameL = [k for k in names]
for w, (c, f, v, nm) in enumerate(W):
    a, b = off[w], off[w+1]; s = a
    for i in range(a+1, b):
        if not CUT[i]: continue
        L = cum[i]-cum[s]
        if L > 0.05:
            e = len(E); A, B = int(nodeOf[INV[s]]), int(nodeOf[INV[i]]); g = len(geom); px, py = XL[s], YL[s]; vi(i-s-1)
            cells = {(px//10000, py//10000), (XL[i]//10000, YL[i]//10000)}
            for j in range(s+1, i):
                vi(zz(XL[j]-px)); vi(zz(YL[j]-py)); px, py = XL[j], YL[j]; cells.add((px//10000, py//10000))
            if L > 700:
                for j in range(s, i):
                    k = int(seg[j]//400)
                    for q in range(1, k+1): cells.add(((XL[j]+(XL[j+1]-XL[j])*q//(k+1))//10000, (YL[j]+(YL[j+1]-YL[j])*q//(k+1))//10000))
            for q in cells: grid[q].append(e)
            m = nm
            if c in (2, 4) and nameL[nm][:2] == '>|' and A in exn: m = nid('>' + exn[A] + nameL[nm][1:])
            E.append((A, B, int(L*10), m, g, v, c, f, min(255, int(cs[i+1]-cs[s+1])), 0)); wedges[w].append(e)
        s = i
log(N, 'junctions', len(E), 'road pieces', len(geom)//1048576, 'MB shapes')
deg = np.zeros(N+1, np.int64)
for e in E: deg[e[0]+1] += 1; deg[e[1]+1] += 1
first = np.cumsum(deg); fill = first.copy(); adj = np.zeros(int(first[-1]), np.int32)
for i, e in enumerate(E):
    adj[fill[e[0]]] = i*2; fill[e[0]] += 1; adj[fill[e[1]]] = i*2+1; fill[e[1]] += 1
bad = set()
for fr, via, to, only in restr:
    if fr not in wayid or to not in wayid: continue
    i = np.searchsorted(u, via)
    if i >= len(u) or u[i] != via or nodeOf[i] < 0: continue
    n = int(nodeOf[i]); fe = [e for e in wedges[wayid[fr]] if n in E[e][:2]]; te = [e for e in wedges[wayid[to]] if n in E[e][:2]]
    if not fe or not te or len(fe) > 2: continue
    if len(fe) == 2 or len(te) > 2:
        if fr != to: fe = fe if len(fe) == 1 else []
    for a in fe:
        fd = a*2 + (0 if E[a][1] == n else 1); out = [int(q) for q in adj[first[n]:first[n+1]]]
        t = {q for q in out if q >> 1 in te}
        for q in out:
            if (q in t) != only and (q >> 1 != a or a in te): bad.add((fd, q))
bad = sorted(bad)
gk = sorted(grid); gi = array('i'); go = array('i', [0])
for k in gk: gi.extend(grid[k]); go.append(len(gi))
nb = bytearray(); no = array('i', [0])
for k in names: nb += k.encode(); no.append(len(nb))
os.makedirs(OUT, exist_ok=True)
with open(f'{OUT}/roads.bin', 'wb') as f:
    f.write(b'WMR1' + struct.pack('<8i', N, len(E), len(adj), len(geom), len(bad), len(gk), len(gi), len(names)) + struct.pack('<i', len(nb)))
    f.write(np.column_stack([nx, ny]).astype('<i4').tobytes()); f.write(first.astype('<i4').tobytes()); f.write(adj.astype('<i4').tobytes())
    f.write(b''.join(struct.pack('<5i2B H 2B 2x', *e) for e in E))
    f.write(np.array(bad, dtype='<i4').reshape(-1, 2).tobytes())
    f.write(np.array([[a, b] for a, b in gk], dtype='<i4').tobytes()); f.write(np.array(go, dtype='<i4').tobytes()); f.write(np.array(gi, dtype='<i4').tobytes())
    f.write(np.array(no, dtype='<i4').tobytes()); f.write(bytes(nb)); f.write(b'\0'*(-len(nb) % 4)); f.write(bytes(geom))
log('roads.bin', os.path.getsize(f'{OUT}/roads.bin')//1048576, 'MB', len(bad), 'blocked turns')
del refs, xs, ys, R, X, Y, inv, u, cum, seg, E, grid, wedges, XL, YL, INV, CUT, adj

# ---------- search
AB = dict(st='street', ave='avenue', av='avenue', blvd='boulevard', dr='drive', rd='road', ln='lane', ct='court', cir='circle', pl='place', ter='terrace', pkwy='parkway', pky='parkway', hwy='highway', trl='trail', sq='square', aly='alley', xing='crossing', tpke='turnpike', plz='plaza', holw='hollow', crk='creek', brg='bridge', mtn='mountain', vly='valley', hts='heights', ext='extension', expy='expressway', cv='cove', pt='point', rte='route', rt='route',
          n='north', s='south', e='east', w='west', ne='northeast', nw='northwest', se='southeast', sw='southwest', mt='mount', ft='fort')
def norm(s):
    t = re.sub(r"['’.]", '', s.lower()); t = re.sub(r'[^a-z0-9]+', ' ', t).split()
    if t and t[0] == 'st' and len(t) > 1: t[0] = 'saint'
    return ' '.join(AB.get(x, x) for x in t)
def title(s): return ' '.join(w if re.search(r'\d', w) and not re.match(r'\d+(st|nd|rd|th)$', w) else w.capitalize() for w in s.split())
log('reading Census address ranges')
T = []
for z in sorted(glob.glob(f'{TIGER}/*addrfeat*.zip')):
    zf = zipfile.ZipFile(z); b = [n[:-4] for n in zf.namelist() if n.endswith('.shp')][0]
    r = shapefile.Reader(shp=io.BytesIO(zf.read(b+'.shp')), dbf=io.BytesIO(zf.read(b+'.dbf')), shx=io.BytesIO(zf.read(b+'.shx')))
    for q in r.iterShapeRecords():
        d = q.record; p = q.shape.points
        if not d['FULLNAME'] or len(p) < 2: continue
        for lo, hi, zp, side in ((d['LFROMHN'], d['LTOHN'], d['ZIPL'], 0), (d['RFROMHN'], d['RTOHN'], d['ZIPR'], 1)):
            if lo and hi and zp and str(lo).isdigit() and str(hi).isdigit(): T.append((d['FULLNAME'], zp, int(lo), int(hi), side, p))
log(len(T), 'address ranges')
mid = np.array([p[len(p)//2] for *_, p in T]); K = np.array([.76, 1]); tree = cKDTree(mid*K); tz = [t[1] for t in T]
zc = defaultdict(Counter)
for h, s, c, z, x, y in addrs:
    if c and z: zc[z][c.strip().title()] += 1
big = [p for p in places if p[1] in ('city', 'town', 'village', 'borough', 'hamlet')]; ptree = cKDTree(np.array([[p[2], p[3]] for p in big])*K)
zxy = defaultdict(list)
for i, z in enumerate(tz):
    if i % 7 == 0: zxy[z].append(mid[i])
city = {z: (zc[z].most_common(1)[0][0] if z in zc else None) for z in set(tz) | set(zc)}
for z in city:
    if not city[z] and zxy[z]: city[z] = big[ptree.query(np.mean(zxy[z], 0)*K)[1]][0]
    city[z] = city[z] or ''
def zipat(P): return [tz[i] for i in tree.query(np.array(P)*K)[1]]
db = f'{OUT}/search.db'
if os.path.exists(db): os.remove(db)
D = sqlite3.connect(db); D.executescript('''PRAGMA page_size=4096;PRAGMA journal_mode=OFF;PRAGMA synchronous=OFF;
CREATE TABLE item(id INTEGER PRIMARY KEY,name TEXT,kind TEXT,sub TEXT,x INT,y INT,w INT,info TEXT);
CREATE VIRTUAL TABLE fts USING fts4(t,content="",tokenize=simple,matchinfo=fts3,prefix="2,4");
CREATE TABLE num(s INT,n INT,x INT,y INT,PRIMARY KEY(s,n)) WITHOUT ROWID;
CREATE TABLE rng(s INT,lo INT,hi INT,x1 INT,y1 INT,x2 INT,y2 INT);CREATE TABLE meta(k TEXT PRIMARY KEY,v TEXT);''')
I = lambda v: round(v*1e6)
def cell(x, y): return f'g{math.floor(x*4)+2000}x{math.floor(y*4)}'
rows = []
PW = dict(city=9, town=8, borough=7, village=6, suburb=5, hamlet=4, neighbourhood=3, locality=2, county=5)
pz = zipat([(p[2], p[3]) for p in places])
seen = set()
for p, z in zip(places, pz):
    w = PW.get(p[1], 1)*10 + (min(9, int(math.log10(p[4]+1)*1.6)) if p[4] else 0); k = (p[0], round(p[2], 2), round(p[3], 2))
    if k in seen or p[1] in ('farm', 'isolated_dwelling', 'plot', 'island', 'islet'): continue
    seen.add(k); rows.append((w+60, p[0], 'town' if w >= 40 else 'area', STATE, p[2], p[3], norm(p[0]) + f' {CODE} {norm(STATE)} ' + z, ''))
oz = zipat([(p[6], p[7]) for p in pois])
for p, z in zip(pois, oz):
    c = p[5] or city.get(z, ''); sub = ', '.join(q for q in (p[4], c) if q); k = (norm(p[0]), round(p[6], 3), round(p[7], 3))
    if k in seen: continue
    seen.add(k); info = json.dumps({a: b for a, b in (('phone', p[9]), ('hours', p[10])) if b}, ensure_ascii=False) if p[9] or p[10] else ''
    rows.append((p[8]*6, p[0], p[1].split(' ')[0] if ' store' not in p[1] and p[1] not in ('gas station', 'fast food', 'post office', 'train station', 'fire station', 'movie theater', 'charging station') else p[1].replace(' supermarket', ''), sub, p[6], p[7], ' '.join((norm(p[0]), p[1], norm(p[2]), p[3], norm(p[4]), norm(c), z)), info))
# streets: one per name and zip code
st = {}
def street(nm, z): 
    k = (norm(nm), z); s = st.get(k)
    if s is None: s = st[k] = {'n': Counter(), 'r': [], 'a': {}, 'p': []}
    return s
for full, z, lo, hi, side, p in T:
    s = street(full, z); s['p'].append(p[len(p)//2])
    a, b = (p[0], p[-1]); ex, ey = (b[0]-a[0])*.76, b[1]-a[1]; L = math.hypot(ex, ey) or 1; q = .00011*(1 if side else -1); ox, oy = ey/L*q/.76, -ex/L*q
    # follow bends: split the range along the shape
    d = [0]
    for i in range(1, len(p)): d.append(d[-1] + math.hypot((p[i][0]-p[i-1][0])*.76, p[i][1]-p[i-1][1]))
    if len(p) > 2 and d[-1] > .005 and abs(hi-lo) > 8:
        step = max(1, len(p)//4); ks = sorted({0, len(p)-1, *range(0, len(p), step)}); prev = lo
        for i, j in zip(ks, ks[1:]):
            h2 = lo + (hi-lo)*d[j]/d[-1]; e = int(h2); e -= (e-lo) % 2
            if j == ks[-1]: e = hi
            s['r'].append((prev, e, p[i][0]+ox, p[i][1]+oy, p[j][0]+ox, p[j][1]+oy)); prev = e
    else: s['r'].append((lo, hi, a[0]+ox, a[1]+oy, b[0]+ox, b[1]+oy))
az = zipat([(a[4], a[5]) for a in addrs]) if addrs else []
for (h, s, c, z, x, y), zz_ in zip(addrs, az):
    m = re.match(r'(\d+)', h)
    if not m: continue
    q = street(s, z if z in city else zz_); q['n'][s] += 2; q['a'].setdefault(int(m[1]), (x, y))
nz = zipat([(a[1], a[2]) for a in named])
for (n, x, y), z in zip(named, nz): q = street(n, z); q['n'][n] += 1; q['p'].append((x, y))
for (k, z), s in st.items():
    pts = s['p'] or list(s['a'].values()); m = pts[len(pts)//2]; nm = s['n'].most_common(1)[0][0] if s['n'] else title(k)
    c = city.get(z, ''); rows.append((3, nm, 'street', f'{c}, {CODE.upper()} {z}'.strip(', '), m[0], m[1], f'{k} {norm(c)} {z} {CODE} {norm(STATE)}', s))
rows.sort(key=lambda r: -r[0])
log(len(rows), 'searchable things,', len(st), 'streets')
na = nr = 0
for i, (w, n, kind, sub, x, y, txt, info) in enumerate(rows, 1):
    s = info if isinstance(info, dict) else None
    D.execute('INSERT INTO item VALUES(?,?,?,?,?,?,?,?)', (i, n, kind, sub, I(x), I(y), w, '' if s else info))
    D.execute('INSERT INTO fts(docid,t) VALUES(?,?)', (i, ' '.join(dict.fromkeys(txt.split())) + ' ' + cell(x, y)))
    if s:
        D.executemany('INSERT OR IGNORE INTO num VALUES(?,?,?,?)', [(i, a, I(b[0]), I(b[1])) for a, b in s['a'].items()]); na += len(s['a'])
        D.executemany('INSERT INTO rng VALUES(?,?,?,?,?,?,?)', [(i, a, b, I(c), I(d), I(e), I(f)) for a, b, c, d, e, f in s['r']]); nr += len(s['r'])
D.execute('CREATE INDEX rs ON rng(s)'); D.execute("INSERT INTO fts(fts) VALUES('optimize')"); D.commit(); D.execute('VACUUM'); D.close()
log('search.db', os.path.getsize(db)//1048576, 'MB', na, 'exact houses', nr, 'number ranges')
