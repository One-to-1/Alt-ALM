"""Probe 73 - ALM's "Unattached": where a deleted folder's records go (gap list, 2026-12-09).

The API reference says a folder DELETE defaults to force-delete-children=n, which "relocates children to Unattached";
probe 69 found the sandbox's built-in test set 0 with parent-id -2, a parent no folder has. Asked here, on re-reads:

  1. a test-set folder holding a test set: DELETE the folder (no flag) -> what is the set's parent-id? Is the folder gone?
  2. a test folder holding a test: the same -> the test's parent-id?
  3. does any test-set-folders / test-folders row with id -2 exist to read?

WRITES. Sandbox only. ALTALM-PROBE-<timestamp> names. The two folders are DELETED - that is the question; the set
and the test are KEPT. The before/after diff attributes the run. Output is ASCII-only and masked.

    python scripts/probe/probe-unattached.py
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
WATCHED = ('test-folders', 'tests', 'requirements', 'test-set-folders', 'test-sets')
MASK = []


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


def body(entity_type, fields):
    """name first, then relational ids, then type discriminators (AlmEntityBody's order)."""
    rank = lambda k: 0 if k == 'name' else 3 if k in ('type-id', 'subtype-id') else 1 if k.endswith('-id') else 2
    ordered = sorted(fields.items(), key=lambda kv: rank(kv[0]))
    return json.dumps({'Fields': [{'Name': k, 'values': [{'value': str(v)}]} for k, v in ordered],
                       'Type': entity_type}).encode()


def main():
    if not SECRETS.exists():
        print('no credentials; nothing to do')
        return 1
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
                                   data=json.dumps({'clientId': c['api_key'], 'secret': c['api_secret']}).encode(),
                                   headers={'Content-Type': 'application/json'})).read()
    xsrf = next((k.value for k in jar if k.name == 'XSRF-TOKEN'), '')

    def call(method, url, data=None):
        h = {'Accept': 'application/json'}
        if method != 'GET':
            h['X-XSRF-TOKEN'] = xsrf
            if data is not None:
                h['Content-Type'] = 'application/json'
        try:
            with op.open(urllib.request.Request(url, data=data, headers=h, method=method), timeout=120) as r:
                return r.status, r.read().decode('utf-8', 'replace')
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode('utf-8', 'replace')

    def short(txt, n=160):
        try:
            j = json.loads(txt)
            if 'Id' in j or 'Title' in j:
                txt = f"{j.get('Id')}: {j.get('Title')}"
        except ValueError:
            pass
        return mask(txt)[:n].replace('\n', ' ')

    proj = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"

    def root_of(collection):
        for sentinel in ('-1', '0'):
            st, txt = call('GET', f'{proj}/{collection}?query={{parent-id[{sentinel}]}}&fields=id,name')
            if st == 200 and json.loads(txt).get('entities'):
                return first_value(json.loads(txt)['entities'][0], 'id')
        return None

    def create(collection, entity, fields):
        st, txt = call('POST', f'{proj}/{collection}', body(entity, fields))
        rid = first_value(json.loads(txt), 'id') if st in (200, 201) else None
        print(f'   create {entity:16} HTTP {st} id={rid}' + ('' if rid else '  ' + short(txt)))
        if not rid:
            raise RuntimeError(f'could not create a {entity}')
        return rid

    def read(collection, rid, fields):
        st, txt = call('GET', f'{proj}/{collection}/{rid}?fields={fields}')
        if st != 200:
            return f'HTTP {st} {short(txt)}'
        j = json.loads(txt)
        return {f: first_value(j, f) for f in fields.split(',')}

    before = probe_state.snapshot(call, proj, WATCHED)
    try:
        test_root = root_of('test-folders')
        set_root = root_of('test-set-folders')
        print(f'roots: test-folders={test_root} test-set-folders={set_root}')
        for coll in ('test-set-folders', 'test-folders'):
            st, txt = call('GET', f'{proj}/{coll}/-2?fields=id,name,parent-id')
            print(f'   GET {coll}/-2  HTTP {st}' + ('' if st != 200 else f"  name-present={bool(first_value(json.loads(txt), 'name'))} parent={first_value(json.loads(txt), 'parent-id')}"))
        for coll, q in (('test-sets', '{parent-id[-2]}'), ('tests', '{parent-id[-2]}')):
            st, txt = call('GET', f'{proj}/{coll}?fields=id&page-size=50&query=' + probe_state.quote(q))
            print(f'   {coll} with parent-id -2 before: ' + (str([first_value(e, "id") for e in json.loads(txt).get("entities", [])]) if st == 200 else f'HTTP {st}'))

        print('-- 1. test lab')
        sf = create('test-set-folders', 'test-set-folder', {'name': PREFIX + '-UF', 'parent-id': set_root})
        s1 = create('test-sets', 'test-set', {'name': PREFIX + '-US', 'parent-id': sf,
                                              'subtype-id': 'hp.qc.test-set.default'})
        st, txt = call('DELETE', f'{proj}/test-set-folders/{sf}')
        print(f'   DELETE test-set-folders/{sf} (no flag)  HTTP {st}' + ('' if st == 200 else '  ' + short(txt)))
        print(f'      folder after: {read("test-set-folders", sf, "id,parent-id")}')
        print(f'      set after:    {read("test-sets", s1, "id,parent-id")}')

        print('-- 2. test plan')
        tf = create('test-folders', 'test-folder', {'name': PREFIX + '-UF', 'parent-id': test_root})
        t1 = create('tests', 'test', {'name': PREFIX + '-UT', 'parent-id': tf, 'subtype-id': 'MANUAL'})
        st, txt = call('DELETE', f'{proj}/test-folders/{tf}')
        print(f'   DELETE test-folders/{tf} (no flag)  HTTP {st}' + ('' if st == 200 else '  ' + short(txt)))
        print(f'      folder after: {read("test-folders", tf, "id,parent-id")}')
        print(f'      test after:   {read("tests", t1, "id,parent-id")}')
    finally:
        print('\n-- what this run changed')
        after = probe_state.snapshot(call, proj, WATCHED)
        rep = probe_state.diff(before, after)
        probe_state.print_diff(rep, before, after, mask)
        call('DELETE', base + '/rest/site-session')
        call('POST', base + '/authentication-point/logout')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
