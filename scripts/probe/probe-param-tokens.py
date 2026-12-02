"""Probe 53 - a <<<parameter>>> token in step text, next to a parameter created directly (P5, 2026-12-02)

P5 makes the generator write parameter tokens into design-step text (Route B, api-ref 6.4) while it keeps
creating every parameter directly (Route A, probe 9) - the spec says provenance keys off the Route A id. What
ALM does when the two meet is unprobed:

  H1  a step whose text carries the ENTITY-ENCODED token of a parameter that already exists does not create a
      second parameter (and says what happens to ref-count / step-parameters)
  H2  a step carrying the token of a parameter that does NOT exist yet registers it (Route B) - so a later
      Route A create of the same name is refused as a duplicate (probe 41), and the generator must create
      parameters BEFORE the steps that name them
  H3  the stored step text keeps the token entity-encoded
  H4  the test's has-params flag
  H5  a generator-style name (`ALTALM-GEN-<run>-PARAM-001`: upper case, digits, hyphens) works as a token - the
      Route A parameter's ref-count moves and no second parameter appears

Every claim judged on a read-back.

WRITES. Sandbox only. ALTALM-PROBE-<timestamp> names, KEPT; a before/after snapshot attributes every row.
Output masked, ASCII.

    python scripts/probe/probe-param-tokens.py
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
WATCHED = ('test-folders', 'tests', 'design-steps', 'test-parameters', 'step-parameters')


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
    print(f'test {test}')

    def params():
        return rows('test-parameters', '{parent-id[' + test + ']}', 'id,name,ref-count')

    def html(text):
        return '<html><body><p>' + text + '</p></body></html>'

    # H1: Route A first, then a step naming it
    user = create('test-parameters', 'test-parameter', [('parent-id', test), ('name', 'user'), ('ref-count', '0')])
    print(f'Route A parameter user -> {user}; parameters now {params()}')
    s1 = create('design-steps', 'design-step', [('name', 'Step 1'), ('parent-id', test),
                                               ('description', html('log in as &lt;&lt;&lt;user&gt;&gt;&gt;'))])
    print(f'H1 step {s1} naming <<<user>>>: parameters now {params()}')
    sp = rows('step-parameters', '{parent-id[' + str(user) + ']}', 'id,used-by-owner-id,used-by-owner-type')
    print(f'   step-parameters on user: {sp}')

    # H2: a step naming a parameter that does not exist yet, then Route A of that name
    s2 = create('design-steps', 'design-step', [('name', 'Step 2'), ('parent-id', test),
                                               ('description', html('type &lt;&lt;&lt;pwd&gt;&gt;&gt; and submit'))])
    print(f'H2 step {s2} naming <<<pwd>>>: parameters now {params()}')
    st, t = call('POST', f'{proj}/test-parameters', body('test-parameter', [('parent-id', test), ('name', 'pwd'),
                                                                             ('ref-count', '0')]))
    print(f'   Route A create of pwd afterwards: HTTP {st} {"" if st in (200, 201) else err(t)}; '
          f'parameters now {params()}')

    # H5: a generator-shaped name
    gname = PREFIX + '-PARAM-001'
    g = create('test-parameters', 'test-parameter', [('parent-id', test), ('name', gname), ('ref-count', '0')])
    s3 = create('design-steps', 'design-step', [('name', 'Step 3'), ('parent-id', test),
                                               ('description', html('use &lt;&lt;&lt;' + gname + '&gt;&gt;&gt; here'))])
    ps = params()
    print(f'H5 generator-named parameter {g}, step {s3}: {len(ps)} parameters; '
          + ', '.join(f"{'GEN' if x['name'] == gname else x['name']}(ref-count {x['ref-count']})" for x in ps))

    # H3 / H4
    for sid in (s1, s2):
        r = rows('design-steps', '{id[' + str(sid) + ']}', 'id,description')
        d = (r[0]['description'] if r else '') or ''
        print(f'H3 step {sid} stored: encoded token kept {"&lt;&lt;&lt;" in d}; raw <<< present {"<<<" in d}; '
              f'text {mask(re.sub(r"<[^>]+>", " ", d)).split()}')
    print(f'H4 test has-params: {rows("tests", "{id[" + test + "]}", "id,has-params")}')

    after = probe_state.snapshot(call, proj, WATCHED)
    print()
    probe_state.print_diff(probe_state.diff(before, after), before, after, mask)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
