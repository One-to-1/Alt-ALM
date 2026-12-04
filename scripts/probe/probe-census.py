"""Probe 69 - can a homepage count records and list "changed since T" cheaply and truthfully? (P7b, 2026-12-04)

READ-ONLY. The sandbox, plus every project in Secrets/alm-read-projects.json by ALIAS only. Output is counts, statuses
and field names - never a project name, record name or field value.

Questions:
  1. Is TotalResults at page-size=1 the COLLECTION total? (Probe 15: page-size=0 reports 0 on a non-empty collection.)
     Checked against the number of rows actually returned at page-size=max, where that fits in one page.
  2. Does a `last-modified[>="T"]` query work on each census collection, and does its TotalResults match its rows?
  3. Does every census collection HAVE a last-modified field (named that)?

    python scripts/probe/probe-census.py
"""
import http.cookiejar
import json
import pathlib
import urllib.error
import urllib.parse
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
c = json.loads((ROOT / 'Secrets' / 'ALM_API_credentials.json').read_text(encoding='utf-8'))
base = str(c['alm_adress']).strip().rstrip('/')
base += '' if base.endswith('/qcbin') else '/qcbin'
MASK = [c['domain'], c['project'], urllib.parse.urlparse(base).netloc, c['api_key'], c['api_secret']]
listing = ROOT / 'Secrets' / 'alm-read-projects.json'
others = json.loads(listing.read_text(encoding='utf-8')) if listing.exists() else {'projects': []}
MASK += [p['name'] for p in others.get('projects', [])]

COLLECTIONS = ['requirements', 'tests', 'test-sets', 'test-instances', 'runs', 'defects', 'releases', 'release-cycles',
               'test-folders', 'test-set-folders', 'requirement-coverages', 'defect-links', 'req-traces']


def mask(s):
    s = str(s)
    for t in MASK:
        if t:
            s = s.replace(t, 'X')
    return s


jar = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
op.open(urllib.request.Request(base + '/rest/oauth2/login', data=json.dumps(
    {'clientId': c['api_key'], 'secret': c['api_secret']}).encode(), headers={'Content-Type': 'application/json'})).read()
xsrf = next((k.value for k in jar if k.name == 'XSRF-TOKEN'), '')


def get(domain, project, path):
    url = f"{base}/rest/domains/{urllib.parse.quote(domain)}/projects/{urllib.parse.quote(project)}{path}"
    req = urllib.request.Request(url, headers={'Accept': 'application/json', 'X-XSRF-TOKEN': xsrf})
    try:
        with op.open(req, timeout=120) as r:
            return r.status, json.loads(r.read() or b'{}')
    except urllib.error.HTTPError as e:
        return e.code, mask(e.read()[:200].decode('utf-8', 'replace'))


def q(s):
    return urllib.parse.quote(s, safe='=&-,')


def census(alias, domain, project, detail):
    print(f'== {alias}')
    for coll in COLLECTIONS:
        st1, one = get(domain, project, f'/{coll}?page-size=1&fields=id')
        if st1 != 200:
            print(f'  {coll:22} page-size=1 -> {st1}')
            continue
        t1 = one.get('TotalResults')
        stm, full = get(domain, project, f'/{coll}?page-size=max&fields=id')
        rows = len(full.get('entities', [])) if stm == 200 else None
        tm = full.get('TotalResults') if stm == 200 else None
        verdict = 'MATCH' if rows is not None and rows == t1 and rows < 2000 else ('PAGE-CAPPED' if rows == 2000 else 'DIFF')
        line = f'  {coll:22} total@1={t1} total@max={tm} rows@max={rows} {verdict}'
        if detail:
            sm, since = get(domain, project, f'/{coll}?page-size=max&fields=id,last-modified&query='
                            + q('{last-modified[>="2026-11-01 00:00:00"]}'))
            if sm == 200:
                line += f' | since-T total={since.get("TotalResults")} rows={len(since.get("entities", []))}'
            else:
                line += f' | since-T -> {sm} {since if isinstance(since, str) else ""}'[:160]
        print(line)


try:
    census('SANDBOX', c['domain'], c['project'], detail=True)
    for p in others.get('projects', []):
        census(p['alias'], others['domain'], p['name'], detail=False)
    # Q3: is the field literally "last-modified" on every census entity? (sandbox metadata)
    print('== last-modified field per entity (sandbox metadata)')
    for ent in ('requirement', 'test', 'test-set', 'test-instance', 'run', 'defect', 'release', 'release-cycle',
                'test-folder', 'test-set-folder', 'requirement-coverage', 'defect-link', 'req-trace'):
        st, b = get(c['domain'], c['project'], f'/customization/entities/{ent}/fields')
        fl = (b.get('Fields') or {}).get('Field') or [] if isinstance(b, dict) else []
        names = [f.get('Name') or f.get('name') for f in fl]
        lm = [n for n in names if n and ('modif' in n or n == 'vts')]
        print(f'  {ent:22} {st} {lm}')
finally:
    try:
        op.open(urllib.request.Request(base + '/rest/authentication-point/logout', method='POST', data=b'',
                                       headers={'X-XSRF-TOKEN': xsrf})).read()
    except Exception:
        pass
