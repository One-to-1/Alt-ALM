"""Probe 44 - the record generator's test chain and defects (P4a S7 prerequisite).

Asked by the P4a build plan before any S7 code depends on the answers:

  0. Field metadata for design-step / test-parameter / step-parameter / defect: required flags,
     types, list ids. (Names, flags and types only - no values.) Plus the users endpoint's shape,
     captured to tests/fixtures/customization-users.json with EVERY string value replaced.
  1. POST step-parameters in AlmEntityBody's canonical order (used-by-owner-id, parent-id,
     used-by-owner-type, actual-value) against a Route-A-only test-parameter whose design step
     carries NO token - the case every generated row hits. If that fails, retry in probe 9's order,
     to separate a field-order failure from a token dependency. Read actual-value back.
  2. Q49: an identical defect-link, req-trace and coverage POSTed a second time - re-read each
     collection filtered on the tuple: did the refusal commit anything?
  3. defect<->defect: B->A after A->B. Refused, or a second row?
  4. DELETE a design-step that a step-parameter references (probe 9.8 saw a 500). Then the order
     that works: step-parameter first, then the step.
  5. Cleanup questions: does DELETE of a defect take its defect-links with it? Does DELETE of a
     covered test leave test-config-coverage rows behind (the long-standing UNVERIFIED)?

Judged on re-reads, not on statuses - probe 4 showed a 5xx can commit.

WRITES. Sandbox only. ALTALM-PROBE-<timestamp> names. Records are KEPT (user, 2026-08-20) except
where deleting is the question (4, 5); the before/after diff attributes the run. Output is
ASCII-only and masked.

    python scripts/probe/probe-gen-test-chain.py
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
USERS_FIXTURE = ROOT / 'tests' / 'fixtures' / 'customization-users.json'
STAMP = datetime.datetime.now().strftime('%Y%m%d-%H%M%S')
PREFIX = 'ALTALM-PROBE-' + STAMP
WATCHED = ('test-folders', 'tests', 'design-steps', 'test-parameters', 'step-parameters',
           'requirements', 'defects', 'req-traces', 'requirement-coverages', 'defect-links',
           'test-config-coverages')
MASK = []

_TYPE_DISCRIMINATORS = ('type-id', 'subtype-id', 'type')


def _rank(field):
    if field == 'name':
        return 0
    if field in _TYPE_DISCRIMINATORS:
        return 3
    return 1 if field.endswith('-id') else 2


def mask(s):
    out = str(s)
    for t in MASK:
        if t:
            out = re.sub(re.escape(t), 'REDACTED', out, flags=re.I)
    return out


def ascii_repr(s):
    return str(s).encode('ascii', 'backslashreplace').decode('ascii')


def first_value(entity, name):
    for f in entity.get('Fields', []) or []:
        if f.get('Name') == name:
            vals = f.get('values') or []
            return vals[0].get('value') if vals else None
    return None


def body(entity_type, fields, canonical=True):
    """The write body. canonical=True sorts by AlmEntityBody's rank (stable); False sends as given."""
    ordered = sorted(fields, key=lambda kv: _rank(kv[0])) if canonical else list(fields)
    return json.dumps({'Fields': [{'Name': k, 'values': [{'value': v}]} for k, v in ordered],
                       'Type': entity_type}).encode()


def masked_shape(v):
    """Every string replaced, structure and value types kept: the fixture must carry no identity."""
    if isinstance(v, dict):
        return {k: ('' if k == 'userAvatarCache' else masked_shape(x)) for k, x in v.items()}
    if isinstance(v, list):
        return [masked_shape(x) for x in v]
    if isinstance(v, str):
        return v if v in ('Y', 'N', 'true', 'false', '') else 'MASKED'
    return v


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
                                   data=json.dumps({'clientId': c['api_key'],
                                                    'secret': c['api_secret']}).encode(),
                                   headers={'Content-Type': 'application/json'})).read()
    xsrf = next((k.value for k in jar if k.name == 'XSRF-TOKEN'), '')

    def call(method, url, data=None, accept='application/json'):
        h = {'Accept': accept}
        if method != 'GET':
            h['X-XSRF-TOKEN'] = xsrf
            if data is not None:
                h['Content-Type'] = 'application/json'
        try:
            with op.open(urllib.request.Request(url, data=data, headers=h, method=method),
                         timeout=120) as r:
                return r.status, r.read()
        except urllib.error.HTTPError as e:
            return e.code, e.read()

    def call_text(method, url, data=None):
        st, raw = call(method, url, data)
        return st, raw.decode('utf-8', 'replace')

    def short(raw, n=200):
        txt = raw.decode('utf-8', 'replace') if isinstance(raw, bytes) else str(raw)
        try:
            j = json.loads(txt)
            if 'Id' in j or 'Title' in j:
                txt = f"{j.get('Id')}: {j.get('Title')}"
        except ValueError:
            pass
        return ascii_repr(mask(txt))[:n].replace('\n', ' ')

    proj = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"
    q = probe_state.quote

    def create(collection, entity, fields, canonical=True, url=None):
        st, raw = call('POST', url or f'{proj}/{collection}', body(entity, fields, canonical))
        rid = None
        if st in (200, 201):
            try:
                rid = first_value(json.loads(raw), 'id')
            except ValueError:
                pass
        return st, rid, raw

    def rows(collection, query, fields='id'):
        st, txt = call_text('GET', f'{proj}/{collection}?page-size=200&fields={fields}&query=' + q(query))
        if st != 200:
            return f'HTTP {st} {short(txt)}'
        return [{f.get('Name'): ((f.get('values') or [{}])[0].get('value')) for f in e.get('Fields', [])}
                for e in (json.loads(txt).get('entities') or [])]

    def get_one(collection, rid, fields):
        st, txt = call_text('GET', f'{proj}/{collection}/{rid}?fields={fields}')
        if st != 200:
            return f'HTTP {st}'
        j = json.loads(txt)
        return {f: first_value(j, f) for f in fields.split(',')}

    def report(label, st, rid, raw):
        tail = '' if st in (200, 201) else '  ' + short(raw)
        print(f'   {label:50} HTTP {st} id={rid}{tail}')

    def total(collection):
        st, txt = call_text('GET', f'{proj}/{collection}?fields=id&page-size=1')
        return json.loads(txt).get('TotalResults') if st == 200 else f'HTTP {st}'

    print(f'SANDBOX. prefix {PREFIX}')
    before = probe_state.snapshot(call_text, proj, WATCHED)
    print('   before: ' + ', '.join(f'{k}={len(before[k])}' + ('?' if '_unreadable' in before[k] else '')
                                     for k in WATCHED) + '\n')

    try:
        # ---- 0: metadata + users ------------------------------------------------------------
        print('-- 0. field metadata (required / type / list) - names only')
        for entity in ('design-step', 'test-parameter', 'step-parameter', 'defect', 'defect-link'):
            st, txt = call_text('GET', f'{proj}/customization/entities/{entity}/fields')
            if st != 200:
                print(f'   {entity}: HTTP {st}')
                continue
            j = json.loads(txt)
            fields = j.get('Fields', {}).get('Field', []) if isinstance(j.get('Fields'), dict) \
                else (j.get('Fields') or [])
            req = [f'{f.get("name")}:{f.get("type")}' for f in fields if f.get('required')]
            print(f'   {entity:15} {len(fields)} fields; required={req}')
            if entity == 'defect':
                lists = [f'{f.get("name")}:list{f.get("list-id")}' for f in fields
                         if f.get('type') == 'LookupList']
                users = [f.get('name') for f in fields if f.get('type') == 'UsersList']
                print(f'   {"":15} lookup fields={lists}')
                print(f'   {"":15} user fields={users}')
            if entity == 'step-parameter':
                print(f'   {"":15} all={[f.get("name") + ":" + str(f.get("type")) for f in fields]}')

        st, txt = call_text('GET', f'{proj}/customization/users')
        users = []
        if st == 200:
            j = json.loads(txt)
            users = j.get('users') or []
            for u in users:
                for k in ('Name', 'FullName', 'email', 'phone'):
                    if u.get(k):
                        MASK.append(str(u[k]))
            USERS_FIXTURE.write_text(json.dumps(masked_shape(j), indent=2) + '\n', encoding='utf-8')
            print(f'   users: HTTP {st}, {len(users)} user(s), keys {sorted(users[0]) if users else []}; '
                  f'masked fixture written')
        else:
            print(f'   users: HTTP {st}')
        me = next((u.get('Name') for u in users if u.get('Name')), '')
        if not me:
            st, txt = call_text('GET', base + '/v2/rest/is-authenticated')
            me = (json.loads(txt).get('AuthenticationInfo') or {}).get('Username', '') if st == 200 else ''
            MASK.append(me)
        print(f'   detected-by will be the project user (masked): {mask(me) if me else "NONE"}')

        # ---- scaffolding: a folder, two tests, two requirements, three defects ---------------
        print('\n-- scaffolding')
        roots = rows('test-folders', '{parent-id[-1]}') or []
        if not isinstance(roots, list) or not roots:
            roots = rows('test-folders', '{parent-id[0]}')
        troot = roots[0]['id']
        st, tfld, raw = create('test-folders', 'test-folder', [('name', PREFIX + '-TFLD'), ('parent-id', troot)])
        report('test folder', st, tfld, raw)
        tests = []
        for n in (1, 2):
            st, tid, raw = create('tests', 'test', [('name', f'{PREFIX}-TEST-{n}'), ('parent-id', tfld),
                                                    ('subtype-id', 'MANUAL')])
            report(f'test {n}', st, tid, raw)
            tests.append(tid)
        reqs = []
        for n in (1, 2):
            st, rid, raw = create('requirements', 'requirement', [('name', f'{PREFIX}-REQ-{n}'),
                                                                  ('parent-id', '0'), ('type-id', '3')])
            report(f'requirement {n}', st, rid, raw)
            reqs.append(rid)
        defects = []
        today = datetime.date.today().isoformat()
        for n in (1, 2, 3):
            st, did, raw = create('defects', 'defect', [('name', f'{PREFIX}-DEF-{n}'), ('detected-by', me),
                                                        ('creation-time', today), ('severity', '3-High')])
            report(f'defect {n} (name, detected-by, creation-time, severity)', st, did, raw)
            defects.append(did)
        t1, t2 = tests
        ra, rb = reqs
        da, db, dc = defects

        # ---- 1: design step, Route-A parameter, step-parameter -------------------------------
        print('\n-- 1. design-step (no token) + Route-A test-parameter + step-parameter')
        html = lambda s: f'<html><body><p>{s}</p></body></html>'  # noqa: E731
        st, step, raw = create('design-steps', 'design-step',
                               [('name', PREFIX + '-STEP-1'), ('parent-id', t1),
                                ('description', html('Do the thing &amp; check')),
                                ('expected', html('It worked'))])
        report('design-step', st, step, raw)
        print(f'   design-step read back: {get_one("design-steps", step, "has-params,step-order") if step else "-"}')
        st, par, raw = create('test-parameters', 'test-parameter',
                              [('name', PREFIX.lower().replace('-', '_') + '_p1'), ('ref-count', '0')],
                              url=f'{proj}/tests/{t1}/test-parameters')
        report('test-parameter (Route A, nested POST)', st, par, raw)
        sp_fields = [('used-by-owner-id', step), ('parent-id', par), ('used-by-owner-type', 'design-step'),
                     ('actual-value', html('value one'))]
        print(f'   canonical order sent: {[k for k, _ in sorted(sp_fields, key=lambda kv: _rank(kv[0]))]}')
        st, sp, raw = create('step-parameters', 'step-parameter', sp_fields)
        report('step-parameter, CANONICAL order', st, sp, raw)
        if not sp:
            print(f'   rows committed for that tuple: '
                  f'{rows("step-parameters", "{parent-id[" + par + "]}", "id,used-by-owner-id")}')
            p9 = [('used-by-owner-type', 'design-step'), ('used-by-owner-id', step), ('parent-id', par),
                  ('actual-value', html('value one'))]
            st, sp, raw = create('step-parameters', 'step-parameter', p9, canonical=False)
            report("step-parameter, PROBE 9's order", st, sp, raw)
        if sp:
            print(f'   step-parameter read back: '
                  f'{get_one("step-parameters", sp, "parent-id,used-by-owner-id,used-by-owner-type,actual-value")}')
            print(f'   test-parameter after: {get_one("test-parameters", par, "ref-count,parent-id")}')
            print(f'   design-step after: {get_one("design-steps", step, "has-params")}')
        # A second step-parameter for the same (parameter, step) pair: refused? second row?
        if sp:
            st, sp2, raw = create('step-parameters', 'step-parameter', sp_fields)
            report('same (parameter, step) a second time', st, sp2, raw)
            print(f'   rows for that parameter now: '
                  f'{len(rows("step-parameters", "{parent-id[" + par + "]}") or [])}')
        # test-level owner, canonical order
        st, spt, raw = create('step-parameters', 'step-parameter',
                              [('used-by-owner-id', t1), ('parent-id', par), ('used-by-owner-type', 'test'),
                               ('actual-value', html('value t'))])
        report('step-parameter owned by the TEST, canonical', st, spt, raw)

        # ---- 2: duplicates (Q49) -------------------------------------------------------------
        print('\n-- 2. Q49: the same link twice, judged by re-read on the tuple')
        def twice(label, collection, entity, fields, query, match):
            for attempt in (1, 2):
                st, lid, raw = create(collection, entity, fields)
                report(f'{label} #{attempt}', st, lid, raw)
            found = rows(collection, query, 'id,' + ','.join(match))
            hit = [r for r in found if all(r.get(k) == v for k, v in match.items())] \
                if isinstance(found, list) else found
            print(f'   rows for the tuple after both: {len(hit) if isinstance(hit, list) else hit}')
        twice('req-trace A->B', 'req-traces', 'req-trace', [('from-req-id', ra), ('to-req-id', rb)],
              '{from-req-id[' + ra + ']}', {'from-req-id': ra, 'to-req-id': rb})
        twice('coverage A->T1', 'requirement-coverages', 'requirement-coverage',
              [('requirement-id', ra), ('test-id', t1), ('entity-type', 'test')],
              '{requirement-id[' + ra + ']}', {'requirement-id': ra, 'test-id': t1})
        twice('defect-link DA->reqA', 'defect-links', 'defect-link',
              [('first-endpoint-id', da), ('second-endpoint-id', ra), ('second-endpoint-type', 'requirement')],
              '{first-endpoint-id[' + da + ']}', {'first-endpoint-id': da, 'second-endpoint-id': ra})

        # ---- 3: defect <-> defect --------------------------------------------------------------
        print('\n-- 3. defect<->defect: A->B, then B->A')
        st, l1, raw = create('defect-links', 'defect-link',
                             [('first-endpoint-id', da), ('second-endpoint-id', db), ('second-endpoint-type', 'defect')])
        report('DA -> DB', st, l1, raw)
        st, l2, raw = create('defect-links', 'defect-link',
                             [('first-endpoint-id', db), ('second-endpoint-id', da), ('second-endpoint-type', 'defect')])
        report('DB -> DA', st, l2, raw)
        both = []
        for d in (da, db):
            r = rows('defect-links', '{first-endpoint-id[' + d + ']}',
                     'id,first-endpoint-id,second-endpoint-id,second-endpoint-type')
            both += [x for x in r if x.get('second-endpoint-type') == 'defect'] if isinstance(r, list) else []
        ids = {x['id'] for x in both}
        print(f'   defect-defect rows between DA and DB: {len(ids)}')
        r = rows('defect-links', '{second-endpoint-id[' + db + ']}', 'id,first-endpoint-id,second-endpoint-type')
        print(f'   rows with DB as SECOND endpoint: {len(r) if isinstance(r, list) else r}')
        st, l3, raw = create('defect-links', 'defect-link',
                             [('first-endpoint-id', dc), ('second-endpoint-id', dc), ('second-endpoint-type', 'defect')])
        report('DC -> DC (self)', st, l3, raw)

        # ---- 4: delete a referenced design step ---------------------------------------------
        print('\n-- 4. DELETE a design-step a step-parameter references')
        if sp:
            st, raw = call('DELETE', f'{proj}/design-steps/{step}')
            print(f'   DELETE design-step with a step-parameter: HTTP {st} {short(raw) if st >= 300 else ""}')
            print(f'   step still there: {get_one("design-steps", step, "id")}; '
                  f'step-parameter still there: {get_one("step-parameters", sp, "id")}')
            left = rows('step-parameters', '{used-by-owner-id[' + step + ']}', 'id,used-by-owner-type')
            if isinstance(left, list):
                for x in left:
                    if x.get('used-by-owner-type') == 'design-step':
                        st, _ = call('DELETE', f'{proj}/step-parameters/{x["id"]}')
                        print(f'   DELETE step-parameter {x["id"]}: HTTP {st}')
            st, raw = call('DELETE', f'{proj}/design-steps/{step}')
            print(f'   DELETE design-step after its step-parameters: HTTP {st} {short(raw) if st >= 300 else ""}')
            print(f'   step gone: {get_one("design-steps", step, "id")}; test-parameter still there: '
                  f'{get_one("test-parameters", par, "id,ref-count")}')

        # ---- 5: cascades a cleanup relies on ------------------------------------------------
        print('\n-- 5. cascades')
        st, lc, raw = create('defect-links', 'defect-link',
                             [('first-endpoint-id', dc), ('second-endpoint-id', t2), ('second-endpoint-type', 'test')])
        report('DC -> T2 (to be orphaned)', st, lc, raw)
        st, raw = call('DELETE', f'{proj}/defects/{dc}')
        print(f'   DELETE defect DC: HTTP {st}; its links remaining: '
              f'{rows("defect-links", "{first-endpoint-id[" + dc + "]}")}, '
              f'link {lc} by id: {get_one("defect-links", lc, "id") if lc else "-"}')
        st, cv, raw = create('requirement-coverages', 'requirement-coverage',
                             [('requirement-id', rb), ('test-id', t2), ('entity-type', 'test')])
        report('coverage B->T2', st, cv, raw)
        tcc_before = total('test-config-coverages')
        cov_left = rows('requirement-coverages', '{requirement-id[' + rb + ']}', 'id,test-id')
        print(f'   test-config-coverages total before deleting T2: {tcc_before}; coverage rows on B: '
              f'{len(cov_left) if isinstance(cov_left, list) else cov_left}')
        st, raw = call('DELETE', f'{proj}/tests/{t2}')
        print(f'   DELETE covered test T2: HTTP {st}')
        cov_left = rows('requirement-coverages', '{requirement-id[' + rb + ']}', 'id,test-id')
        print(f'   test-config-coverages total after: {total("test-config-coverages")}; coverage rows on B: '
              f'{len(cov_left) if isinstance(cov_left, list) else cov_left}')
    finally:
        print('\n-- what this run changed')
        after = probe_state.snapshot(call_text, proj, WATCHED)
        rep = probe_state.diff(before, after)
        probe_state.print_diff(rep, before, after, mask)
        call('DELETE', base + '/rest/site-session')
        call('POST', base + '/authentication-point/logout')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
