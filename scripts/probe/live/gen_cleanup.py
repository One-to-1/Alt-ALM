"""P4a S6 live check, through the running BFF on :8080 - sandbox only.

The before/after/cleanup diffs are taken ALM-direct (probe_state.snapshot) because milestones and
req-traces have no grid, and because the direct snapshot also reports `modified`.

Prints only pseudonyms, counts, run ids, record ids and status codes.
"""
import http.cookiejar
import json
import pathlib
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

ROOT = pathlib.Path(sys.argv[1])
sys.path.insert(0, str(ROOT / 'scripts' / 'probe'))
import probe_state  # noqa: E402

BASE = 'http://localhost:8080'
HDR = {'Content-Type': 'application/json', 'Accept': 'application/json', 'Origin': BASE}
WATCHED = ['test-folders', 'tests', 'requirements', 'requirement-coverages', 'req-traces',
           'design-steps', 'test-parameters', 'step-parameters', 'defects', 'defect-links']


def call(method, path, body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(BASE + path, data=data, method=method, headers=HDR)
    try:
        with urllib.request.urlopen(req, timeout=900) as r:
            return r.status, json.loads(r.read() or b'null')
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, {'raw': raw[:200].decode(errors='replace')}


# ---- ALM-direct session (reads only) ----------------------------------------------------------
c = json.loads((ROOT / 'Secrets' / 'ALM_API_credentials.json').read_text(encoding='utf-8'))
alm = str(c['alm_adress']).strip().rstrip('/')
if not alm.endswith('/qcbin'):
    alm += '/qcbin'
jar = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
op.open(urllib.request.Request(alm + '/rest/oauth2/login',
                               data=json.dumps({'clientId': c['api_key'], 'secret': c['api_secret']}).encode(),
                               headers={'Content-Type': 'application/json'})).read()
xsrf = next((k.value for k in jar if k.name == 'XSRF-TOKEN'), '')
proj = f"{alm}/rest/domains/{c['domain']}/projects/{c['project']}"


def alm_text(method, url, data=None):
    h = {'Accept': 'application/json'}
    if method != 'GET':
        h['X-XSRF-TOKEN'] = xsrf
    try:
        with op.open(urllib.request.Request(url, data=data, headers=h, method=method), timeout=120) as r:
            return r.status, r.read().decode('utf-8', 'replace')
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode('utf-8', 'replace')


def rows(collection, fields, query=None):
    q = f'&query={probe_state.quote(query)}' if query else ''
    st, txt = alm_text('GET', f'{proj}/{collection}?fields={fields}&page-size=2000{q}')
    assert st == 200, (collection, st)
    out = []
    for e in json.loads(txt).get('entities') or []:
        out.append({f.get('Name'): ((f.get('values') or [{}])[0].get('value')) for f in e.get('Fields', [])})
    return out


def counts(diff, key):
    bad = [k for k, v in diff.items() if v.get('unreadable')]
    assert not bad, ('unreadable in snapshot', bad)
    return {k: len(v.get(key, [])) for k, v in diff.items() if v.get(key)}


try:
    projects = call('GET', '/api/projects')[1]
    for p in projects:
        st, cfg = call('GET', f"/api/generator/config?domain={p['domain']}&project={p['project']}")
        if st == 200 and cfg['target']['sandbox']:
            D, P = p['domain'], p['project']
            break
    run_id = sys.argv[2]
    q = f'/api/generator/runs/{run_id}/cleanup?domain={D}&project={P}'
    st, cp = call('POST', q, {'mode': 'REPLAY'})
    print('cleanup preview', st, len(cp.get('items', [])), cp.get('refused'))
    st, done = call('POST', q, {'mode': 'REPLAY', 'execute': True, 'previewedDigest': cp['digest']})
    print('cleanup execute', st, done.get('result', done))
    now = probe_state.snapshot(alm_text, proj, WATCHED)
    print('now', {k: len(v) for k, v in now.items()})
    left = {k: [i for i, r in v.items() if (r.get('name') or '').startswith('ALTALM-GEN-' + run_id)] for k, v in now.items()}
    print('rows of the run left', {k: v for k, v in left.items() if v})
finally:
    alm_text('DELETE', alm + '/rest/site-session')
