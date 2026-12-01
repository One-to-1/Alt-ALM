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
    # ---- target --------------------------------------------------------------------------------
    projects = call('GET', '/api/projects')[1]
    sandbox = None
    for p in projects:
        st, cfg = call('GET', f"/api/generator/config?domain={p['domain']}&project={p['project']}")
        if st == 200 and cfg['target']['sandbox']:
            sandbox = p
            break
    D, P = sandbox['domain'], sandbox['project']
    st, cfg = call('GET', f'/api/generator/config?domain={D}&project={P}')
    print('config', st, cfg['target']['pseudonym'], 'sandbox', cfg['target']['sandbox'],
          'plannable', cfg['plannable'], 'executable', cfg['executable'])

    before = probe_state.snapshot(alm_text, proj, WATCHED)
    assert not [k for k, v in before.items() if '_unreadable' in v], before
    print('baseline', {k: len(v) for k, v in before.items()})

    plan = {'domain': D, 'project': P, 'seed': sys.argv[2] if len(sys.argv) > 2 else '20261203',
            'counts': {'testFolders': 1, 'testsPerFolder': 2, 'requirements': 2,
                       'designStepsPerTest': 3, 'parametersPerTest': 2, 'defects': 4},
            'density': {'coveragePerRequirement': 0.5, 'stepParameterDensity': 0.5, 'defectLinkDensity': 0.9},
            'options': {'testSubtypeId': 'MANUAL', 'dateAnchor': None}}
    st1, pv1 = call('POST', '/api/generator/preview', plan)
    if st1 != 200:
        print('preview refused', st1, pv1)
        raise SystemExit(1)
    st2, pv2 = call('POST', '/api/generator/preview', pv1['plan'])
    pc = pv1['preview']['counts']
    print('preview', st1, st2, 'runIds', pv1['preview']['runId'], pv2['preview']['runId'])
    print('  counts', pc)
    print('  problems', pv1['preview']['problems'])
    print('  unverified', pv1['preview'].get('unverified'))
    print('  stamped anchor', pv1['plan']['options'].get('dateAnchor'),
          'containerTypeId', pv1['plan']['options'].get('containerTypeId'))
    same = (pc == pv2['preview']['counts'] and pv1['preview']['levels'] == pv2['preview']['levels']
            and pv1['plan'] == pv2['plan'])
    print('  two previews agree apart from the run id:', same)

    run_id = pv1['preview']['runId']
    st, acc = call('POST', '/api/generator/runs', {'plan': pv1['plan'], 'runId': run_id,
                                                  'previewedDigest': pv1['preview']['digest']})
    print('start ->', st, acc)
    t0 = time.time()
    states = []
    while True:
        st, prog = call('GET', f'/api/generator/runs/{run_id}')
        if not states or states[-1] != prog['state']:
            states.append(prog['state'])
        if prog['state'] != 'RUNNING' or time.time() - t0 > 600:
            break
        time.sleep(1)
    print('status path', states, f"{prog['done']}/{prog['total']}", 'halt', prog['halt'],
          'rows/min', prog['throughput']['rowsPerMinute'], f'{time.time() - t0:.0f}s')
    print('  final status body keys', sorted(prog))
    if prog.get('outcomes'):
        print('  outcomes', prog['outcomes'])

    mid = probe_state.snapshot(alm_text, proj, WATCHED)
    d1 = probe_state.diff(before, mid)
    added = counts(d1, 'added')
    print('delta after run: added', added)
    print('  modified', {k: v['modified'] for k, v in d1.items() if v.get('modified')})
    print('  removed', counts(d1, 'removed'))
    print('  added == preview counts:', {k: v for k, v in added.items()} == {k: v for k, v in pc.items() if v})

    prefix = f"{cfg['prefix']}-{run_id}-"
    named = [k for k in WATCHED if k not in ('requirement-coverages', 'req-traces', 'step-parameters', 'defect-links')]
    names_ok = all((mid[k][i]['name'] or '').startswith(prefix)
                   for k in named if k in d1 for i in d1[k]['added'])
    print('every added named row carries', prefix + '*:', names_ok)

    # ---- structure -----------------------------------------------------------------------------
    import re
    st, utxt = alm_text('GET', f'{proj}/customization/users')
    users = {u.get('Name') for u in json.loads(utxt).get('users', [])}
    defs = rows('defects', 'id,detected-by,severity,priority,creation-time', f"{{name['{prefix}*']}}")
    print('defects', len(defs), 'detected-by is a project user:', all(d['detected-by'] in users for d in defs),
          'severity set:', all(d['severity'] for d in defs), 'creation-time set:', all(d['creation-time'] for d in defs))
    new_sp = set(d1.get('step-parameters', {}).get('added', []))
    steps = {r['id']: r for r in rows('design-steps', 'id,parent-id,has-params', f"{{name['{prefix}*']}}")}
    params = {r['id']: r for r in rows('test-parameters', 'id,parent-id,ref-count', f"{{name['{prefix}*']}}")}
    sps = []
    for pid in params:
        sps += [r for r in rows('step-parameters', 'id,parent-id,used-by-owner-id,used-by-owner-type,actual-value',
                                f'{{parent-id[{pid}]}}') if r['id'] in new_sp]
    same_test = all(steps[r['used-by-owner-id']]['parent-id'] == params[r['parent-id']]['parent-id'] for r in sps)
    pairs = [(r['parent-id'], r['used-by-owner-id']) for r in sps]
    vals = all(re.search(r'<p>value-\d+</p>', r['actual-value'] or '') for r in sps)
    print('step-parameters', len(sps), 'same test:', same_test, 'unique pairs:', len(pairs) == len(set(pairs)),
          'actual-value round-trips:', vals, 'ref-counts', sorted({p['ref-count'] for p in params.values()}))
    new_dl = set(d1.get('defect-links', {}).get('added', []))
    dls = []
    for d in defs:
        dls += [r for r in rows('defect-links', 'id,first-endpoint-id,second-endpoint-id,second-endpoint-type',
                                f"{{first-endpoint-id[{d['id']}]}}") if r['id'] in new_dl]
    dd = [(r['first-endpoint-id'], r['second-endpoint-id']) for r in dls if r['second-endpoint-type'] == 'defect']
    print('defect-links', len(dls), 'types', sorted({r['second-endpoint-type'] for r in dls}),
          'defect pairs unordered-unique:', len({frozenset(p) for p in dd}) == len(dd), 'self:', sum(a == b for a, b in dd))

    # ---- cleanup -------------------------------------------------------------------------------
    q = f'/api/generator/runs/{run_id}/cleanup?domain={D}&project={P}'
    st, cp = call('POST', q, {'mode': 'REPLAY'})
    if st != 200:
        print('cleanup preview FAILED', st, cp)
        raise SystemExit(1)
    print('cleanup preview', st, 'rows', len(cp['items']), 'toDelete', cp['toDelete'], 'refused', cp['refused'])
    st, done = call('POST', q, {'mode': 'REPLAY', 'execute': True, 'previewedDigest': cp['digest']})
    print('cleanup execute', st, done.get('result', done))

    after = probe_state.snapshot(alm_text, proj, WATCHED)
    d2 = probe_state.diff(before, after)
    print('vs baseline after cleanup: added', counts(d2, 'added'), 'removed', counts(d2, 'removed'))
    print('  modified', {k: v['modified'] for k, v in d2.items() if v.get('modified')})
finally:
    alm_text('DELETE', alm + '/rest/site-session')
