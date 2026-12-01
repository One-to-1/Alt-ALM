"""P4a S5 live check, through the running BFF on :8080 — sandbox only.

Prints only pseudonyms, counts, run ids and status codes; never a real domain/project name.
"""
import json
import sys
import time
import urllib.error
import urllib.request

sys.path.insert(0, sys.argv[1])  # scripts/probe
import probe_state  # noqa: E402

BASE = 'http://localhost:8080'
HDR = {'Content-Type': 'application/json', 'Accept': 'application/json', 'Origin': BASE}


def call(method, path, body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(BASE + path, data=data, method=method, headers=HDR)
    try:
        with urllib.request.urlopen(req, timeout=600) as r:
            return r.status, json.loads(r.read() or b'null')
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, {'raw': raw[:200].decode(errors='replace')}


COLLECTIONS = ['requirements', 'test-folders', 'tests', 'requirement-coverages']

projects = call('GET', '/api/projects')[1]
sandbox = next(p for p in projects if p['writable'])  # sorted writable-first; the policy's sandbox
# Identify the sandbox exactly: the config endpoint's target says which project is the sandbox.
for p in projects:
    st, cfg = call('GET', f"/api/generator/config?domain={p['domain']}&project={p['project']}")
    if st == 200 and cfg['target']['sandbox']:
        sandbox = p
        break
D, P = sandbox['domain'], sandbox['project']
st, cfg = call('GET', f'/api/generator/config?domain={D}&project={P}')
print('config', st, cfg['target']['pseudonym'], 'sandbox', cfg['target']['sandbox'],
      'plannable', cfg['plannable'], 'executable', cfg['executable'], 'prefix', cfg['prefix'])

before = probe_state.snapshot_bff(call, COLLECTIONS)
print('baseline', {c: len(v) for c, v in before.items()})

plan = {'domain': D, 'project': P, 'seed': '20261130',
        'counts': {'testFolders': 1, 'testsPerFolder': 2, 'requirements': 3},
        'density': {'coveragePerRequirement': 0.7},
        'options': {'testSubtypeId': 'MANUAL', 'dateAnchor': None}}
st1, pv1 = call('POST', '/api/generator/preview', plan)
st2, pv2 = call('POST', '/api/generator/preview', pv1['plan'])
print('preview', st1, st2, 'target', pv1['target']['pseudonym'], 'runIds', pv1['preview']['runId'],
      pv2['preview']['runId'], 'counts', pv1['preview']['counts'], 'problems', len(pv1['preview']['problems']))
same = (pv1['preview']['counts'] == pv2['preview']['counts']
        and pv1['preview']['levels'] == pv2['preview']['levels']
        and pv1['plan'] == pv2['plan'])
print('two previews of the same plan agree apart from the run id:', same)

stale = call('POST', '/api/generator/runs', {'plan': pv1['plan'], 'runId': pv1['preview']['runId'],
                                            'previewedDigest': '0' * 64})
print('stale digest ->', stale[0], stale[1].get('code'))

run_id = pv1['preview']['runId']
st, acc = call('POST', '/api/generator/runs', {'plan': pv1['plan'], 'runId': run_id,
                                              'previewedDigest': pv1['preview']['digest']})
print('start ->', st, acc)
second = call('POST', '/api/generator/runs', {'plan': pv2['plan'], 'runId': pv2['preview']['runId'],
                                             'previewedDigest': pv2['preview']['digest']})
print('second start while running ->', second[0], second[1].get('code'))

t0 = time.time()
states = []
while True:
    st, prog = call('GET', f'/api/generator/runs/{run_id}')
    if not states or states[-1] != prog['state']:
        states.append(prog['state'])
    if prog['state'] != 'RUNNING' or time.time() - t0 > 300:
        break
    time.sleep(0.5)
print('status path', states, f"{prog['done']}/{prog['total']}", 'halt', prog['halt'],
      'rows/min', prog['throughput']['rowsPerMinute'])

mid = probe_state.snapshot_bff(call, COLLECTIONS)
added = probe_state.diff_bff(before, mid)
print('delta after run', {c: len(r['added']) for c, r in added.items()},
      'removed', {c: len(r['removed']) for c, r in added.items()})
prefix = f"{cfg['prefix']}-{run_id}-"
names_ok = all((mid[c][i]['name'] or '').startswith(prefix)
               for c, r in added.items() if c != 'requirement-coverages' for i in r['added'])
print('every added named row carries', prefix + '*:', names_ok)

q = f'/api/generator/runs/{run_id}/cleanup?domain={D}&project={P}'
st, cp = call('POST', q, {'mode': 'REPLAY'})
print('cleanup preview', st, 'rows', len(cp['items']), 'toDelete', cp['toDelete'], 'refused', len(cp['refused']))
bad = call('POST', q, {'mode': 'REPLAY', 'execute': True, 'previewedDigest': '0' * 64})
print('cleanup with a stale digest ->', bad[0], bad[1].get('code'))
st, done = call('POST', q, {'mode': 'REPLAY', 'execute': True, 'previewedDigest': cp['digest']})
print('cleanup execute', st, done['result'])

after = probe_state.snapshot_bff(call, COLLECTIONS)
print('delta vs baseline after cleanup', probe_state.diff_bff(before, after) or 'NONE')
