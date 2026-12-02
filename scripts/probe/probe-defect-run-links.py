"""Probe 54 - can a defect be linked to a test instance, a run and a run step? (P6 deferred probe, 2026-12-02)

Probe 38 verified defect-links whose far end is a defect, requirement, test, test-set or test-config, and left
`test-instance`, `run` and `run-step` UNVERIFIED because the sandbox had none (spec section 9). P4b made runs
exist. Stock ALM's everyday flow - a step fails, the tester files a defect from it - writes exactly these links.

  H1-H3  POST defect-links with second-endpoint-type test-instance / run / run-step commits (201), and the
         row reads back with that type and id
  H4     the link is found from the far end: defect-links?query={second-endpoint-id[X];second-endpoint-type[T]}
  H5     a duplicate of one of them is refused like the verified five (probe 44: 500, nothing committed)

Every claim judged on a read-back.

WRITES. Sandbox only. ALTALM-PROBE-<timestamp> names, KEPT; a before/after snapshot attributes every row.
Output masked, ASCII.

    python scripts/probe/probe-defect-run-links.py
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
           'defects', 'defect-links')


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
    tset = create('test-sets', 'test-set', [('name', PREFIX + '-SET'), ('parent-id', sfld),
                                            ('subtype-id', 'hp.qc.test-set.default')])
    inst = create('test-instances', 'test-instance', [('cycle-id', tset), ('test-id', test),
                                                     ('subtype-id', 'hp.qc.test-instance.MANUAL')])
    put('test-instances', 'test-instance', inst, [('status', 'Not Completed')])
    run = rows('runs', '{testcycl-id[' + inst + ']}', 'id')[-1]['id']
    step = rows('run-steps', '{parent-id[' + run + ']}', 'id')[0]['id']
    who = rows('defects', '{}', 'id,detected-by')
    user = next((d['detected-by'] for d in who if d.get('detected-by')), None)
    defect = create('defects', 'defect', [('name', PREFIX + '-DEF'), ('detected-by', user),
                                          ('creation-time', datetime.date.today().isoformat()), ('severity', '2-Medium')])
    print(f'chain: instance {inst}, run {run}, run-step {step}, defect {defect}')
    if not defect:
        return 1

    def link(far_type, far_id):
        st, t = call('POST', f'{proj}/defect-links', body('defect-link', [
            ('first-endpoint-id', defect), ('second-endpoint-id', far_id), ('second-endpoint-type', far_type)]))
        lid = first_value(json.loads(t), 'id') if st in (200, 201) else None
        return st, lid, ('' if st in (200, 201) else err(t))

    for label, far_type, far_id in (('H1', 'test-instance', inst), ('H2', 'run', run), ('H3', 'run-step', step)):
        st, lid, e = link(far_type, far_id)
        back = rows('defect-links', '{id[' + str(lid) + ']}', 'id,first-endpoint-id,second-endpoint-id,second-endpoint-type') if lid else []
        print(f'{label} defect -> {far_type} {far_id}: HTTP {st} {e}; read back {back}')
        # H4: from the far end
        found = rows('defect-links', '{second-endpoint-id[' + far_id + '];second-endpoint-type[' + far_type + ']}',
                     'id,first-endpoint-id')
        print(f'   H4 from the {far_type}: {found}')

    st, lid, e = link('run', run)
    print(f'H5 duplicate defect -> run: HTTP {st} {e}; links to the run now '
          f'{len(rows("defect-links", "{second-endpoint-id[" + run + "];second-endpoint-type[run]}", "id"))}')

    after = probe_state.snapshot(call, proj, WATCHED)
    print()
    probe_state.print_diff(probe_state.diff(before, after), before, after, mask)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
