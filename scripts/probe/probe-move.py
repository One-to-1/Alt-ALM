"""Probe 72 - moving a record to another folder: is a parent-id PUT a move? (gap list, 2026-12-09)

The feasibility matrix scores "Move" PARTIAL on the assumption that a PUT of parent-id reparents a record; no probe
ever wrote one. Asked here, each judged on a RE-READ, never on the status (probe 4: a 5xx can commit):

  1. a test       -> PUT tests/{id}        {parent-id: other test folder}
  2. a test folder -> PUT test-folders/{id} {parent-id: other test folder}   (does its test come along?)
  3. a requirement with a child -> PUT requirements/{id} {parent-id: other requirement}
     (does hierarchical-path follow? does the child come along?)
  4. a test set   -> PUT test-sets/{id}    {parent-id: other test-set folder}
  5. cycles: a test folder under its own child, a requirement under its own child - refused? committed?

WRITES. Sandbox only. ALTALM-PROBE-<timestamp> names. Records are KEPT (user, 2026-08-20); the before/after diff
attributes the run. Output is ASCII-only and masked.

    python scripts/probe/probe-move.py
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

    def move(label, collection, entity, rid, new_parent, fields='id,parent-id'):
        before = read(collection, rid, fields)
        st, txt = call('PUT', f'{proj}/{collection}/{rid}', body(entity, {'parent-id': new_parent}))
        after = read(collection, rid, fields)
        moved = isinstance(after, dict) and after.get('parent-id') == str(new_parent)
        print(f'   {label:44} HTTP {st}' + ('' if st == 200 else '  ' + short(txt)))
        print(f'      before {before}')
        print(f'      after  {after}  -> {"MOVED" if moved else "NOT moved"}')
        return st, moved

    st, txt = call('GET', f'{proj}/customization/entities/requirement/types')
    types = [(t.get('id'), t.get('name')) for t in (json.loads(txt).get('types') or [])] if st == 200 else []
    folder_type = next((i for i, n in types if (n or '').lower() == 'folder'), None)
    leaf_type = next((i for i, n in types if (n or '').lower() not in ('folder', 'business model')), None)
    print(f'requirement types: {len(types)}; folder type-id={folder_type}, leaf type-id={leaf_type}')

    before = probe_state.snapshot(call, proj, WATCHED)
    try:
        test_root = root_of('test-folders')
        set_root = root_of('test-set-folders')
        print(f'roots: test-folders={test_root} test-set-folders={set_root}\n')

        print('-- 1/2. test plan')
        fa = create('test-folders', 'test-folder', {'name': PREFIX + '-FA', 'parent-id': test_root})
        fb = create('test-folders', 'test-folder', {'name': PREFIX + '-FB', 'parent-id': test_root})
        fc = create('test-folders', 'test-folder', {'name': PREFIX + '-FC', 'parent-id': fa})
        t1 = create('tests', 'test', {'name': PREFIX + '-T1', 'parent-id': fa, 'subtype-id': 'MANUAL'})
        t2 = create('tests', 'test', {'name': PREFIX + '-T2', 'parent-id': fc, 'subtype-id': 'MANUAL'})
        move('test T1: FA -> FB', 'tests', 'test', t1, fb)
        move('folder FC (holding T2): FA -> FB', 'test-folders', 'test-folder', fc, fb, 'id,parent-id,hierarchical-path')
        print(f'      T2 after its folder moved: {read("tests", t2, "id,parent-id")}')
        print('-- 5a. cycle: FB under its own child FC')
        move('folder FB -> under FC (its child)', 'test-folders', 'test-folder', fb, fc, 'id,parent-id,hierarchical-path')

        print('\n-- 3. requirements')
        ra = create('requirements', 'requirement', {'name': PREFIX + '-RA', 'parent-id': 0, 'type-id': folder_type})
        rb = create('requirements', 'requirement', {'name': PREFIX + '-RB', 'parent-id': 0, 'type-id': folder_type})
        rc = create('requirements', 'requirement', {'name': PREFIX + '-RC', 'parent-id': ra, 'type-id': leaf_type})
        rd = create('requirements', 'requirement', {'name': PREFIX + '-RD', 'parent-id': rc, 'type-id': leaf_type})
        hp = 'id,parent-id,hierarchical-path'
        move('requirement RC (holding RD): RA -> RB', 'requirements', 'requirement', rc, rb, hp)
        print(f'      RD after its parent moved: {read("requirements", rd, hp)}')
        print('-- 5b. cycle: RB under its own grandchild RD')
        move('requirement RB -> under RD', 'requirements', 'requirement', rb, rd, hp)

        print('\n-- 4. test lab')
        sa = create('test-set-folders', 'test-set-folder', {'name': PREFIX + '-SA', 'parent-id': set_root})
        sb = create('test-set-folders', 'test-set-folder', {'name': PREFIX + '-SB', 'parent-id': set_root})
        s1 = create('test-sets', 'test-set', {'name': PREFIX + '-S1', 'parent-id': sa,
                                              'subtype-id': 'hp.qc.test-set.default'})
        move('test set S1: SA -> SB', 'test-sets', 'test-set', s1, sb)
        move('test-set folder SA -> under SB', 'test-set-folders', 'test-set-folder', sa, sb)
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
