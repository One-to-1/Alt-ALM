"""Probe 51 - can the generator's cleanup remove what a run leaves behind? (P4b S2, 2026-12-02)

P4b S2 makes the generator start runs (a `Not Completed` PUT on an instance, probe 49) and set their verdicts.
Its REPLAY cleanup deletes children before parents, so it must know how runs go away:

  H1  `DELETE runs/{id}` removes a run (and its run-steps go with it).
  H2  `DELETE test-instances/{id}` on an instance that HAS a run either cascades to the run, or is refused -
      which one decides whether cleanup must delete runs first.
  H3  `DELETE test-sets/{id}` on a set whose instance has a run: cascade, or refused?

Every claim is judged on a READ-BACK, never on the HTTP status (probe 30).

WRITES. Sandbox only. Records named ALTALM-PROBE-<timestamp>-*, kept unless the experiment deletes them; a
before/after snapshot attributes every row. Output masked, ASCII.

    python scripts/probe/probe-run-delete.py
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
WATCHED = ('test-folders', 'tests', 'design-steps', 'test-set-folders', 'test-sets', 'test-instances', 'runs',
           'run-steps')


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

    tfld = create('test-folders', 'test-folder', [('name', PREFIX + '-TFLD'), ('parent-id', root('test-folders'))])
    test = create('tests', 'test', [('name', PREFIX + '-TEST'), ('parent-id', tfld), ('subtype-id', 'MANUAL')])
    create('design-steps', 'design-step', [('name', 'Step 1'), ('parent-id', test),
                                           ('description', '<html><body>Do it</body></html>')])
    sfld = create('test-set-folders', 'test-set-folder', [('name', PREFIX + '-SFLD'),
                                                          ('parent-id', root('test-set-folders'))])
    sets, insts = [], []
    for n in (1, 2, 3):
        s = create('test-sets', 'test-set', [('name', f'{PREFIX}-SET{n}'), ('parent-id', sfld),
                                             ('subtype-id', 'hp.qc.test-set.default')])
        i = create('test-instances', 'test-instance', [('cycle-id', s), ('test-id', test),
                                                      ('subtype-id', 'hp.qc.test-instance.MANUAL')])
        sets.append(s)
        insts.append(i)
    print(f'chain: test {test}, sets {sets}, instances {insts}')
    if not all(insts):
        return 1

    def runs_of(i):
        return rows('runs', '{testcycl-id[' + i + ']}', 'id,status')

    def steps_of(r):
        return rows('run-steps', '{parent-id[' + r + ']}', 'id,status')

    def exists(collection, rid):
        return bool(rows(collection, '{id[' + rid + ']}', 'id'))

    run_ids = []
    for i in insts:
        st, e = put('test-instances', 'test-instance', i, [('status', 'Not Completed')])
        rs = runs_of(i)
        run_ids.append(rs[-1]['id'] if rs else None)
        print(f'start instance {i}: HTTP {st} {e}; runs {[r["id"] for r in rs]}, '
              f'steps of latest {len(steps_of(rs[-1]["id"])) if rs else "-"}')
    if not all(run_ids):
        return 1

    # H1
    r = run_ids[0]
    steps = [s['id'] for s in steps_of(r)]
    st, t = call('DELETE', f'{proj}/runs/{r}')
    print(f'\nH1 DELETE runs/{r}: HTTP {st} {"" if st in (200, 204) else err(t)}')
    print(f'   run exists after: {exists("runs", r)}; its steps {steps} still present: '
          f'{[s for s in steps if exists("run-steps", s)]}; instance {insts[0]} exists: '
          f'{exists("test-instances", insts[0])}, now {rows("test-instances", "{id[" + insts[0] + "]}", "id,status")}')

    # H2
    i, r = insts[1], run_ids[1]
    steps = [s['id'] for s in steps_of(r)]
    st, t = call('DELETE', f'{proj}/test-instances/{i}')
    print(f'\nH2 DELETE test-instances/{i} (has run {r}): HTTP {st} {"" if st in (200, 204) else err(t)}')
    print(f'   instance exists after: {exists("test-instances", i)}; run {r} exists: {exists("runs", r)}; '
          f'steps still present: {[s for s in steps if exists("run-steps", s)]}')

    # H3
    s, i, r = sets[2], insts[2], run_ids[2]
    st, t = call('DELETE', f'{proj}/test-sets/{s}')
    print(f'\nH3 DELETE test-sets/{s} (instance {i} has run {r}): HTTP {st} {"" if st in (200, 204) else err(t)}')
    print(f'   set exists after: {exists("test-sets", s)}; instance exists: {exists("test-instances", i)}; '
          f'run exists: {exists("runs", r)}')

    after = probe_state.snapshot(call, proj, WATCHED)
    print()
    probe_state.print_diff(probe_state.diff(before, after), before, after, mask)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
