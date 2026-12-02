"""Probe 49 - the manual-run flow Alt-ALM's Test Lab (P3) will drive: what exactly does each status PUT do?

Probe 6 established that `POST runs` cannot work here and that `PUT test-instances/{id}` with a status makes
ALM synthesize a `Fast_Run` (3/3, always with a FINAL status, Passed). The Test Lab UI needs more than that:

  H1  a status of `Not Completed` also synthesizes a run, so "Start run" can exist before any verdict.
  H2  a SECOND status PUT on the same instance creates ANOTHER run (one PUT = one run), rather than updating
      the first. If so, "set the verdict" must go to the RUN, not the instance, or every edit adds a run.
  H3  the run's run-steps are copied from the design steps (probe 6) with status `No Run`, and
      `PUT run-steps/{id}` stores status + actual.
  H4  `PUT runs/{id}` with a status stores it, and the instance's status follows the run (probe 6: "mirrors").
  H4b the instance follows its LATEST run: a status PUT on the newest run moves the instance, one on an
      older run does not.
  H5  a run-step status change does NOT move the run's status (probe 6, one direction only) - re-checked
      from a `Not Completed` run, the case the UI actually starts from.

Every claim is judged on a READ-BACK, never on the HTTP status (probe 30).

WRITES. Sandbox only. Records named ALTALM-PROBE-<timestamp>-*, KEPT (user, 2026-08-20); a before/after
snapshot attributes every row created, runs included (they cannot carry the prefix). Output masked, ASCII.

    python scripts/probe/probe-run-flow.py
"""
import datetime
import http.cookiejar
import json
import pathlib
import re
import urllib.error
import urllib.parse
import urllib.request

import probe_state

ROOT = pathlib.Path(__file__).resolve().parents[2]
SECRETS = ROOT / 'Secrets' / 'ALM_API_credentials.json'
PREFIX = 'ALTALM-PROBE-' + datetime.datetime.now().strftime('%Y%m%d-%H%M%S')
MASK = []
WATCHED = ('test-folders', 'tests', 'design-steps', 'test-set-folders', 'test-sets', 'test-instances', 'runs')


def mask(s):
    out = str(s)
    for t in MASK:
        if t:
            out = re.sub(re.escape(t), 'REDACTED', out, flags=re.I)
    return out.encode('ascii', 'backslashreplace').decode('ascii')


def first_value(entity, name):
    for f in entity.get('Fields', []) or []:
        if f.get('Name') == name:
            vals = f.get('values') or []
            return vals[0].get('value') if vals else None
    return None


def main():
    c = json.loads(SECRETS.read_text(encoding='utf-8'))
    base = str(c['alm_adress']).strip().rstrip('/')
    if not base.endswith('/qcbin'):
        base += '/qcbin'
    for k in ('api_key', 'api_secret', 'domain', 'project'):
        if c.get(k):
            MASK.append(str(c[k]))
    MASK.append(urllib.parse.urlparse(base).netloc)

    jar = http.cookiejar.CookieJar()
    op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
    op.open(urllib.request.Request(base + '/rest/oauth2/login',
                                   data=json.dumps({'clientId': c['api_key'],
                                                    'secret': c['api_secret']}).encode(),
                                   headers={'Content-Type': 'application/json'})).read()
    xsrf = next((k.value for k in jar if k.name == 'XSRF-TOKEN'), '')

    def call(method, url, body=None):
        headers = {'Accept': 'application/json'}
        if method != 'GET':
            headers['X-XSRF-TOKEN'] = xsrf
        if body is not None:
            headers['Content-Type'] = 'application/json'
        try:
            with op.open(urllib.request.Request(url, data=body, headers=headers, method=method)) as r:
                return r.status, r.read().decode('utf-8', 'replace')
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode('utf-8', 'replace')

    proj = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"

    def body(entity_type, pairs):
        return json.dumps({'Fields': [{'Name': n, 'values': [{'value': v}]} for n, v in pairs],
                           'Type': entity_type}).encode()

    def err(t):
        try:
            return mask(json.loads(t).get('Title', t))[:160]
        except ValueError:
            return mask(t)[:160]

    def create(collection, entity_type, pairs):
        st, t = call('POST', f'{proj}/{collection}', body(entity_type, pairs))
        if st not in (200, 201):
            print(f'  create {collection}: HTTP {st} {err(t)}')
            return None
        return first_value(json.loads(t), 'id')

    def put(collection, entity_type, rid, pairs):
        st, t = call('PUT', f'{proj}/{collection}/{rid}', body(entity_type, pairs))
        return st, ('' if st in (200, 201) else err(t))

    def rows(collection, query, fields):
        st, t = call('GET', f'{proj}/{collection}?query={probe_state.quote(query)}&fields={fields}'
                            f'&page-size=100&order-by={{id[ASC]}}')
        if st != 200:
            print(f'  read {collection}: HTTP {st} {err(t)}')
            return []
        return [{f: first_value(e, f) for f in fields.split(',')} for e in json.loads(t).get('entities') or []]

    def root(collection):
        r = rows(collection, '{parent-id[-1]}', 'id,name') or rows(collection, '{parent-id[0]}', 'id,name')
        return r[0]['id'] if r else None

    print(f'SANDBOX. prefix {PREFIX}\n')
    before = probe_state.snapshot(call, proj, WATCHED)

    # ---- the chain: test (2 design steps) -> test set -> instance ----
    tfld = create('test-folders', 'test-folder', [('name', PREFIX + '-TFLD'), ('parent-id', root('test-folders'))])
    test = create('tests', 'test', [('name', PREFIX + '-TEST'), ('parent-id', tfld), ('subtype-id', 'MANUAL')])
    for n in (1, 2):
        create('design-steps', 'design-step', [('name', f'Step {n}'), ('parent-id', test),
                                               ('description', f'<html><body>Do {n}</body></html>'),
                                               ('expected', f'<html><body>Result {n}</body></html>')])
    sfld = create('test-set-folders', 'test-set-folder', [('name', PREFIX + '-SFLD'),
                                                          ('parent-id', root('test-set-folders'))])
    tset = create('test-sets', 'test-set', [('name', PREFIX + '-SET'), ('parent-id', sfld),
                                            ('subtype-id', 'hp.qc.test-set.default')])
    inst = create('test-instances', 'test-instance', [('cycle-id', tset), ('test-id', test),
                                                     ('subtype-id', 'hp.qc.test-instance.MANUAL')])
    print(f'chain: test {test}, set {tset}, instance {inst}')
    if not inst:
        return 1

    def inst_status():
        r = rows('test-instances', '{id[' + inst + ']}', 'id,status')
        return r[0]['status'] if r else None

    def runs():
        return rows('runs', '{testcycl-id[' + inst + ']}', 'id,name,status')

    print(f'instance starts: status={inst_status()}, runs={len(runs())}\n')

    # H1 / H2
    for status in ('Not Completed', 'Passed', 'Failed'):
        st, e = put('test-instances', 'test-instance', inst, [('status', status)])
        rs = runs()
        print(f'PUT instance status={status}: HTTP {st} {e}')
        print(f'   instance reads {inst_status()!r}; runs now {len(rs)}: '
              + ', '.join(f"{r['id']}={r['status']}" for r in rs))

    rs = runs()
    if not rs:
        print('\nno run synthesized - H3..H5 cannot be tested')
        return 0
    run = rs[0]['id']  # the first, created by 'Not Completed' if H1 holds
    print(f'\nworking on run {run} ({rs[0]["status"]})')

    # H3
    step_fields = 'id,name,status,actual,desstep-id,step-order'
    steps = rows(f'runs/{run}/run-steps', '{}', step_fields) or rows('run-steps', '{parent-id[' + run + ']}', step_fields)
    print(f'run-steps: {len(steps)} -> ' + ', '.join(f"{s['id']}:{s['name']}={s['status']}" for s in steps))
    if steps:
        sid = steps[0]['id']
        st, e = put(f'runs/{run}/run-steps', 'run-step', sid, [('status', 'Passed'), ('actual', 'as expected')])
        print(f'PUT runs/{run}/run-steps/{sid} status=Passed, actual: HTTP {st} {e}')
        if st not in (200, 201):
            st, e = put('run-steps', 'run-step', sid, [('status', 'Passed'), ('actual', 'as expected')])
            print(f'   retry PUT run-steps/{sid}: HTTP {st} {e}')
        back = rows(f'runs/{run}/run-steps', '{id[' + sid + ']}', step_fields) or \
            rows('run-steps', '{id[' + sid + ']}', step_fields)
        print(f'   read back: {back}')
        # H5
        print(f'   run {run} status after a step change: {rows("runs", "{id[" + run + "]}", "id,status")}')

    # H4
    st, e = put('runs', 'run', run, [('status', 'Blocked')])
    print(f'\nPUT runs/{run} status=Blocked: HTTP {st} {e}')
    print(f'   run reads {rows("runs", "{id[" + run + "]}", "id,status")}; instance reads {inst_status()!r}; '
          f'runs for instance: {len(runs())}')

    # H4b
    latest = runs()[-1]['id']
    st, e = put('runs', 'run', latest, [('status', 'Passed')])
    print(f'PUT runs/{latest} (the latest) status=Passed: HTTP {st} {e}')
    print(f'   run reads {rows("runs", "{id[" + latest + "]}", "id,status")}; instance reads {inst_status()!r}; '
          f'runs for instance: {len(runs())}')

    after = probe_state.snapshot(call, proj, WATCHED)
    print()
    probe_state.print_diff(probe_state.diff(before, after), before, after, mask)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
