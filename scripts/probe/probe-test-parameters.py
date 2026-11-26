"""Probe 41 - test parameters as a UI feature, not a generator recipe.

Probe 9 settled how to CREATE a test parameter (`POST tests/{id}/test-parameters` with `name` +
`ref-count`) and that `PUT default-value` works. That is the generator's half. A Parameters tab on
a test needs answers probe 9 never asked:

  1. Does the FLAT collection read `test-parameters?query={parent-id[T]}` work, and return exactly
     what the nested `tests/{T}/test-parameters` does? The tab path reads flat collections only.
  2. What does a create RETURN - an entity with an id? And with `ref-count` omitted, is it still the
     opaque 500 naming TP_REF_COUNT (the BFF's AlmWriteRetry case), or something else now?
  3. A DUPLICATE name on the same test: refused cleanly (4xx), refused as 5xx, or a second row?
  4. Awkward names - spaces, non-ASCII, `<>`, a 260-char name: what is refused and how?
  5. PUT name / description / default-value / order: do they round-trip? Are memo values wrapped
     in <html><body>?
  6. RENAME a parameter a design step uses (via an entity-encoded <<<token>>>): does the step's
     text follow the rename, or is the step left pointing at a name that no longer exists?
  7. DELETE an unused parameter (and again - 404?). DELETE a USED one (ref-count 1): refused, or
     allowed with the step left dangling?
  8. What does a parameter write do to the parent TEST's ver-stamp?
  9. Does the flat read honour order-by={order[ASC]}?

Judged on re-reads, not on statuses - probe 4 showed a 5xx can commit.

WRITES. Sandbox only. ALTALM-PROBE-<timestamp> names. Records are KEPT (user, 2026-08-20); the
before/after diff attributes the run. Deletes in step 7 are the feature under test, not cleanup.
Output is ASCII-only.

    python scripts/probe/probe-test-parameters.py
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
STAMP = datetime.datetime.now().strftime('%Y%m%d-%H%M%S')
PREFIX = 'ALTALM-PROBE-' + STAMP
# Parameter names get a short token: ALM parameter names are identifiers in step text.
PTOK = 'p41_' + datetime.datetime.now().strftime('%H%M%S')
WATCHED = ('tests', 'test-parameters', 'design-steps')
MASK = []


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


def body(entity_type, fields):
    return json.dumps({'Fields': [{'Name': k, 'values': [{'value': v}]} for k, v in fields],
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
                                   data=json.dumps({'clientId': c['api_key'],
                                                    'secret': c['api_secret']}).encode(),
                                   headers={'Content-Type': 'application/json'})).read()
    xsrf = next((k.value for k in jar if k.name == 'XSRF-TOKEN'), '')

    def call(method, url, data=None, ctype='application/json'):
        h = {'Accept': 'application/json'}
        if method != 'GET':
            h['X-XSRF-TOKEN'] = xsrf
            if data is not None:
                h['Content-Type'] = ctype
        try:
            with op.open(urllib.request.Request(url, data=data, headers=h, method=method),
                         timeout=120) as r:
                return r.status, r.read()
        except urllib.error.HTTPError as e:
            return e.code, e.read()

    def call_text(method, url, data=None):
        st, raw = call(method, url, data)
        return st, raw.decode('utf-8', 'replace')

    def short(raw, n=220):
        return ascii_repr(mask(raw.decode('utf-8', 'replace')))[:n].replace('\n', ' ')

    proj = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"
    q = probe_state.quote

    def params_flat(tid, extra=''):
        st, raw = call('GET', f'{proj}/test-parameters?page-size=200&query='
                              + q('{parent-id[' + str(tid) + ']}') + extra)
        if st != 200:
            return st, None
        return st, [{k: first_value(e, k) for k in ('id', 'name', 'order', 'ref-count',
                                                     'default-value', 'description')}
                    for e in json.loads(raw).get('entities') or []]

    def params_nested(tid):
        st, raw = call('GET', f'{proj}/tests/{tid}/test-parameters?page-size=200')
        if st != 200:
            return st, None
        return st, [{k: first_value(e, k) for k in ('id', 'name')}
                    for e in json.loads(raw).get('entities') or []]

    def test_ver(tid):
        st, raw = call('GET', f'{proj}/tests/{tid}')
        return first_value(json.loads(raw), 'ver-stamp') if st == 200 else f'HTTP {st}'

    def create(tid, name, with_ref=True):
        f = [('name', name)] + ([('ref-count', '0')] if with_ref else [])
        return call('POST', f'{proj}/tests/{tid}/test-parameters', body('test-parameter', f))

    def names(rows):
        return [ascii_repr(r['name']) for r in rows or []]

    print(f'SANDBOX. prefix {PREFIX}, param token {PTOK}')
    before = probe_state.snapshot(call_text, proj, WATCHED)
    print('   before: ' + ', '.join(f'{k}={len(before[k])}' for k in WATCHED) + '\n')

    try:
        # ---- subject: a fresh test, in the folder of an existing ALTALM test -------------------
        st, txt = call_text('GET', f'{proj}/tests?page-size=1&fields=id,parent-id&query='
                                   + q('{name[ALTALM-*]}'))
        ents = json.loads(txt).get('entities') if st == 200 else None
        if not ents:
            print(f'   no ALTALM test to borrow a folder from (HTTP {st}); stopping')
            return 1
        folder = first_value(ents[0], 'parent-id')
        st, raw = call('POST', f'{proj}/tests',
                       body('test', [('name', PREFIX + '-test'), ('parent-id', folder),
                                     ('subtype-id', 'MANUAL')]))
        if st not in (200, 201):
            print(f'   test create HTTP {st}: {short(raw)}')
            return 1
        tid = first_value(json.loads(raw), 'id')
        print(f'-- subject test: {tid}')

        # ---- 2 + 8: create, response, parent effect -------------------------------------------
        print('\n-- 2/8. create: what comes back, and what happens to the parent test')
        v0 = test_ver(tid)
        st, raw = create(tid, PTOK + '_a')
        try:
            j = json.loads(raw)
            print(f'   HTTP {st}: id={first_value(j, "id")!r} name={first_value(j, "name")!r} '
                  f'order={first_value(j, "order")!r} ref-count={first_value(j, "ref-count")!r} '
                  f'parent-id={first_value(j, "parent-id")!r}')
        except ValueError:
            print(f'   HTTP {st}: {short(raw)}')
        print(f'   test ver-stamp before={v0} after={test_ver(tid)}')
        st, raw = create(tid, PTOK + '_noref', with_ref=False)
        print(f'   without ref-count -> HTTP {st}: {short(raw, 200)}')
        create(tid, PTOK + '_b')
        create(tid, PTOK + '_c')

        # ---- 1 + 9: flat vs nested read, ordering --------------------------------------------
        print('\n-- 1/9. flat read vs nested read; order-by')
        st_f, flat = params_flat(tid)
        st_n, nested = params_nested(tid)
        print(f'   flat   HTTP {st_f}: {names(flat)}')
        print(f'   nested HTTP {st_n}: {names(nested)}')
        print(f'   same ids: {sorted(r["id"] for r in flat or []) == sorted(r["id"] for r in nested or [])}')
        print(f'   flat row fields: {sorted((flat or [{}])[0].keys())} '
              f'orders={[r["order"] for r in flat or []]}')
        st_d, desc = params_flat(tid, '&order-by=' + q('{order[DESC]}'))
        print(f'   order-by order DESC HTTP {st_d}: {names(desc)}')

        # ---- 3: duplicate ---------------------------------------------------------------------
        print('\n-- 3. duplicate name on the same test')
        st, raw = create(tid, PTOK + '_a')
        print(f'   HTTP {st}: {short(raw, 200)}')
        print(f'   rows named _a now: {sum(1 for n in names(params_flat(tid)[1]) if n == PTOK + "_a")}')
        st, raw = create(tid, (PTOK + '_A'))
        print(f'   case-only variant _A -> HTTP {st}  {"" if st in (200, 201) else short(raw, 160)}')

        # ---- 4: awkward names -----------------------------------------------------------------
        print('\n-- 4. awkward names')
        for label, nm in (('space', PTOK + ' sp'), ('non-ASCII', PTOK + '_über'),
                          ('angle', PTOK + '<x>'), ('dot+dash', PTOK + '.d-x'),
                          ('long 260', PTOK + '_' + 'L' * 250), ('empty', '')):
            st, raw = create(tid, nm)
            stored = [n for n in names(params_flat(tid)[1]) if n == ascii_repr(nm)]
            print(f'   {label:10} HTTP {st}  stored exactly: {bool(stored)}'
                  + ('' if st in (200, 201) else f'  {short(raw, 150)}'))

        rows = params_flat(tid)[1] or []
        a = next((r for r in rows if r['name'] == PTOK + '_a'), None)
        b = next((r for r in rows if r['name'] == PTOK + '_b'), None)
        cc = next((r for r in rows if r['name'] == PTOK + '_c'), None)

        # ---- 5: PUT round-trip ----------------------------------------------------------------
        print('\n-- 5. PUT description / default-value / order / name')
        if b:
            for field, val in (('description', 'plain desc'), ('default-value', 'dv 1'),
                               ('order', '1'), ('name', PTOK + '_b2')):
                v0 = test_ver(tid)
                st, raw = call('PUT', f'{proj}/test-parameters/{b["id"]}',
                               body('test-parameter', [(field, val)]))
                got = first_value(json.loads(raw), field) if st == 200 else None
                print(f'   {field:14} HTTP {st}  reads back: {ascii_repr(got)!r}  '
                      f'test ver {v0}->{test_ver(tid)}'
                      + ('' if st == 200 else f'  {short(raw, 150)}'))
            print(f'   orders after order=1: '
                  f'{[(ascii_repr(r["name"])[-3:], r["order"]) for r in params_flat(tid)[1] or []]}')
            st, raw = call('PUT', f'{proj}/test-parameters/{b["id"]}',
                           body('test-parameter', [('name', PTOK + '_c')]))
            print(f'   rename onto an existing name -> HTTP {st}  {short(raw, 160)}')

        # ---- 6: rename a USED parameter -------------------------------------------------------
        print('\n-- 6. rename a parameter a design step uses')
        tok = '&lt;&lt;&lt;' + PTOK + '_a&gt;&gt;&gt;'
        st, raw = call('POST', f'{proj}/design-steps',
                       body('design-step', [('name', 'Step 1'), ('parent-id', tid),
                                            ('description', f'<html><body>Use {tok} here</body></html>')]))
        sid = first_value(json.loads(raw), 'id') if st in (200, 201) else None
        print(f'   step create HTTP {st} id={sid}')
        if a and sid:
            a_now = next((r for r in params_flat(tid)[1] or [] if r['id'] == a['id']), {})
            print(f'   _a ref-count after the step: {a_now.get("ref-count")!r}')
            st, raw = call('PUT', f'{proj}/test-parameters/{a["id"]}',
                           body('test-parameter', [('name', PTOK + '_a2')]))
            print(f'   rename _a -> _a2: HTTP {st}  {"" if st == 200 else short(raw, 160)}')
            st, raw = call('GET', f'{proj}/design-steps/{sid}')
            d = first_value(json.loads(raw), 'description') or ''
            m = re.findall(r'(?:&lt;|<){3}([^&<>]*)(?:&gt;|>){3}', d)
            print(f'   step text tokens now: {[ascii_repr(x) for x in m]}')
            print(f'   params now: {names(params_flat(tid)[1])[:6]}')

        # ---- 7: delete ------------------------------------------------------------------------
        print('\n-- 7. delete')
        if cc:
            st, raw = call('DELETE', f'{proj}/test-parameters/{cc["id"]}')
            print(f'   unused  -> HTTP {st}  {"" if st == 200 else short(raw, 160)}')
            print(f'   still listed: {any(r["id"] == cc["id"] for r in params_flat(tid)[1] or [])}')
            st, raw = call('DELETE', f'{proj}/test-parameters/{cc["id"]}')
            print(f'   again   -> HTTP {st}  {short(raw, 160)}')
        if a and sid:
            st, raw = call('DELETE', f'{proj}/test-parameters/{a["id"]}')
            print(f'   USED (ref-count>0) -> HTTP {st}  {short(raw, 200)}')
            print(f'   still listed: {any(r["id"] == a["id"] for r in params_flat(tid)[1] or [])}')
            st, raw = call('GET', f'{proj}/design-steps/{sid}')
            d = first_value(json.loads(raw), 'description') if st == 200 else ''
            print(f'   step text after: {ascii_repr(re.sub("<[^>]+>", "", d or ""))[:120]!r}')

    finally:
        print('\n-- what this run changed')
        after = probe_state.snapshot(call_text, proj, WATCHED)
        report = probe_state.diff(before, after)
        probe_state.print_diff(report, before, after, mask)
        call('DELETE', base + '/rest/site-session')
        call('POST', base + '/authentication-point/logout')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
