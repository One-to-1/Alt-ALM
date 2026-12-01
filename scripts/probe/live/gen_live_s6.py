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
           'release-folders', 'releases', 'release-cycles', 'milestones']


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

    plan = {'domain': D, 'project': P, 'seed': sys.argv[2] if len(sys.argv) > 2 else '20261201',
            'counts': {'testFolders': 1, 'testsPerFolder': 2, 'requirements': 2,
                       'requirementDepth': 3, 'requirementFanout': 2,
                       'releaseFolders': 1, 'releasesPerFolder': 2,
                       'cyclesPerRelease': 2, 'milestonesPerRelease': 1},
            'density': {'coveragePerRequirement': 0.7, 'tracesPerRequirement': 0.3},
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
    named = [k for k in WATCHED if k not in ('requirement-coverages', 'req-traces')]
    names_ok = all((mid[k][i]['name'] or '').startswith(prefix)
                   for k in named if k in d1 for i in d1[k]['added'])
    print('every added named row carries', prefix + '*:', names_ok)

    # ---- structure -----------------------------------------------------------------------------
    reqs = {r['id']: r for r in rows('requirements', 'id,parent-id,type-id,name', f"{{name['{prefix}*']}}")}
    def depth(i):
        n = 1
        while reqs[i]['parent-id'] in reqs:
            i = reqs[i]['parent-id']
            n += 1
        return n
    depths = {}
    for i in reqs:
        depths[depth(i)] = depths.get(depth(i), 0) + 1
    parents = {r['parent-id'] for r in reqs.values()}
    leaves = [i for i in reqs if i not in parents]
    print('requirements', len(reqs), 'per depth', dict(sorted(depths.items())),
          'top-level parents', sorted({r['parent-id'] for r in reqs.values() if r['parent-id'] not in reqs}))
    print('  type-id of containers', sorted({reqs[i]['type-id'] for i in reqs if i in parents}),
          'of leaves', sorted({reqs[i]['type-id'] for i in leaves}))

    rels = {r['id']: r for r in rows('releases', 'id,parent-id,start-date,end-date', f"{{name['{prefix}*']}}")}
    rf = rows('release-folders', 'id,parent-id', f"{{name['{prefix}*']}}")
    print('release folders', [(r['id'], 'parent', r['parent-id']) for r in rf])
    print('releases', [(i, 'in', r['parent-id'], r['start-date'], r['end-date']) for i, r in rels.items()])
    ok = True
    for coll in ('release-cycles', 'milestones'):
        pf = 'parent-id'
        kids = rows(coll, f'id,{pf},start-date,end-date', f"{{name['{prefix}*']}}")
        for k in kids:
            r = rels.get(k[pf])
            inside = r is not None and r['start-date'] < k['start-date'] <= k['end-date'] < r['end-date']
            ok &= inside
            print(f'  {coll[:-1]} {k["id"]} under release {k[pf]}: {k["start-date"]}..{k["end-date"]} strictly inside: {inside}')
    print('every cycle/milestone strictly inside its release:', ok)

    new_tr = set(d1.get('req-traces', {}).get('added', []))
    tr = [t for t in rows('req-traces', 'id,from-req-id,to-req-id') if t['id'] in new_tr]
    edges = {(t['from-req-id'], t['to-req-id']) for t in tr}
    print('traces', len(tr), 'self', sum(a == b for a, b in edges),
          'reverse pairs', sum((b, a) in edges for a, b in edges) // 2,
          'both ends generated', all(a in reqs and b in reqs for a, b in edges),
          'per-requirement max', max([sum(1 for a, _ in edges if a == x) for x in reqs] or [0]))
    new_cov = set(d1.get('requirement-coverages', {}).get('added', []))
    cov = [r for r in rows('requirement-coverages', 'id,requirement-id,test-id') if r['id'] in new_cov]
    print('coverage', len(cov), 'all on leaves', all(r['requirement-id'] in leaves for r in cov))

    # ---- cleanup -------------------------------------------------------------------------------
    q = f'/api/generator/runs/{run_id}/cleanup?domain={D}&project={P}'
    st, cp = call('POST', q, {'mode': 'REPLAY'})
    print('cleanup preview', st, 'rows', len(cp['items']), 'toDelete', cp['toDelete'], 'refused', cp['refused'])
    st, done = call('POST', q, {'mode': 'REPLAY', 'execute': True, 'previewedDigest': cp['digest']})
    print('cleanup execute', st, done.get('result', done))

    after = probe_state.snapshot(alm_text, proj, WATCHED)
    d2 = probe_state.diff(before, after)
    print('vs baseline after cleanup: added', counts(d2, 'added'), 'removed', counts(d2, 'removed'))
    print('  modified', {k: v['modified'] for k, v in d2.items() if v.get('modified')})
finally:
    alm_text('DELETE', alm + '/rest/site-session')
