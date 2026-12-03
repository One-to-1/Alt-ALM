"""Probe 65 - Dashboard View page content, and what the entity list says about BPM (#125, 2026-12-03).

READ-ONLY, sandbox only. Output masked: counts, ids, field names and sub-types only - never the descriptors' baseUrl,
which carries the host, domain and project.

    python scripts/probe/probe-dashboard.py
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


def mask(s):
    s = str(s)
    for t in MASK:
        s = s.replace(t, 'X')
    return s


jar = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
op.open(urllib.request.Request(base + '/rest/oauth2/login', data=json.dumps(
    {'clientId': c['api_key'], 'secret': c['api_secret']}).encode(), headers={'Content-Type': 'application/json'})).read()
xsrf = next((k.value for k in jar if k.name == 'XSRF-TOKEN'), '')
rest = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"


def call(method, path, body=None):
    req = urllib.request.Request(rest + path, method=method, data=None if body is None else json.dumps(body).encode(),
                                 headers={'Accept': 'application/json', 'Content-Type': 'application/json',
                                          'X-XSRF-TOKEN': xsrf})
    try:
        with op.open(req, timeout=60) as r:
            return r.status, json.loads(r.read() or b'{}')
    except urllib.error.HTTPError as e:
        return e.code, mask(e.read()[:300].decode('utf-8', 'replace'))


def fv(e, n):
    for f in e.get('Fields', []):
        if f['Name'] == n:
            v = f.get('values') or []
            return v[0].get('value') if v else None



try:
    st, ents = call('GET', '/customization/entities')
    descs = ents.get('EntityResourceDescriptors', []) if isinstance(ents, dict) else []
    print('entity types', st, len(descs))
    for d in descs:
        if d['Name'].startswith(('dashboard', 'bpm')):
            first = d.get('IsFirstLevelResource') or {}
            print('  ', d['Name'], d.get('Table'), 'url', first.get('url'), 'first-level', first.get('value'))
    for e in ('dashboard-page-item', 'bpm-link'):
        st, b = call('GET', f'/customization/entities/{e}/fields')
        fl = (b.get('Fields') or {}).get('Field') or [] if isinstance(b, dict) else []
        print(e, 'fields', st, [f.get('Name') or f.get('name') for f in fl])

    st, pages = call('GET', '/dashboard-pages?fields=id,parent-id,type,public')
    print('dashboard-pages', st, pages.get('TotalResults'))
    for p in pages.get('entities', [])[:3]:
        pid = fv(p, 'id')
        for path in (f'/dashboard-page-items?query={{parent-id[{pid}]}}', f'/dashboard-pages/{pid}/dashboard-page-items',
                     f'/dashboard-pages/{pid}/items?page-size=max'):
            st, r = call('GET', path.replace('{', '%7B').replace('}', '%7D').replace('[', '%5B').replace(']', '%5D'))
            print('  ', path.replace(pid, 'P'), st, r.get('TotalResults') if isinstance(r, dict) else '')
        st, items = call('GET', f'/dashboard-pages/{pid}/items')
        ids = [fv(i, 'analysis-item-id') for i in items.get('entities', [])]
        for i in items.get('entities', []):
            print('   cell', [fv(i, k) for k in ('position-row', 'position-column', 'width', 'height')])
        if ids:
            q = urllib.parse.quote('{id[' + ' OR '.join(ids) + ']}', safe='')
            st, a = call('GET', '/analysis-items?fields=id,sub-type&query=' + q)
            print('   targets', st, sorted(fv(e, 'sub-type') or '' for e in a.get('entities', [])))

    st, f = call('GET', '/dashboard-folders?page-size=100&fields=id,parent-id,logical-name')
    print('dashboard-folders', st, f.get('TotalResults'),
          'roots', sum(1 for e in f.get('entities', []) if fv(e, 'parent-id') == '-1'))
    for path in ('/bpm-folders', '/bpm-links', '/business-models', '/bpm-models', '/bpm-elements', '/bpm-paths'):
        st, r = call('GET', path + '?page-size=1')
        print(path, st, r.get('TotalResults') if isinstance(r, dict) else '')
except Exception as e:  # noqa: BLE001 - a probe reports, masked, and stops
    print('error', mask(e))
