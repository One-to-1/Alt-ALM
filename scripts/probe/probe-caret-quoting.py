"""Probe 56 - how does ALM's query grammar take a value quoted with carets, ^...^? (P6, 2026-12-02)

ALM's own favorites store filter values like ^Requirements\\Some Folder^ (seen read-only on an enrolled project).
AlmQuery wraps any value containing whitespace in double quotes (probe 26), so such a favorite reached ALM as
"^...^" and the grid answered 500. Before AlmQuery treats ^...^ as already quoted, settle the grammar:

  H1  {f[^v^]} matches exactly what {f["v"]} matches, for a multi-word v (carets are a quote form)
  H2  {f["^v^"]} - the double wrapping AlmQuery produced - is refused (5xx/4xx), reproducing the grid failure
  H3  father-name takes the same quote forms, with the value as ALM's favorites write it (^<parent path>^)
  H4  father-name filters a whole SUBTREE by backslash path (checked on a folder with grandchildren)

Result (2026-12-03): H2 and H4 confirmed, double quotes refused on father-name even without whitespace. H1 is
FALSE: on requirement status (a multi-word lookup value) ^v^ is a 500 while "v" matches the group - carets quote path
values only. See live-probe-log.md, probe 56.

READ-ONLY. Sandbox only. Output masked, ASCII: counts and statuses, never names.

    python scripts/probe/probe-caret-quoting.py
"""
import http.cookiejar
import json
import pathlib
import re
import urllib.error
import urllib.parse
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
SECRETS = ROOT / 'Secrets' / 'ALM_API_credentials.json'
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
    rest = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"

    def get(path):
        req = urllib.request.Request(rest + path, headers={'Accept': 'application/json'})
        try:
            with op.open(req, timeout=60) as r:
                return r.status, json.loads(r.read() or b'{}')
        except urllib.error.HTTPError as e:
            return e.code, None

    def count(coll, field, literal):
        q = urllib.parse.quote('{' + field + '[' + literal + ']}', safe='')
        st, body = get(f'/{coll}?page-size=2000&fields=id&query={q}')
        return st, (None if body is None else body.get('TotalResults'))

    try:
        st, body = get('/requirements?page-size=2000&fields=id,name,father-name')
        req_rows = (body or {}).get('entities', [])
        fn = next((first_value(r, 'father-name') for r in req_rows if first_value(r, 'father-name')), '')
        shape = re.sub(r'[0-9]', '9', re.sub(r'[A-Za-z]', 'a', fn))
        print(f'requirements read: {st}, {len(req_rows)} rows; a father-name has the shape {shape!r}')
        cases = []
        for coll in ('requirements', 'tests', 'defects', 'test-sets', 'releases'):
            st, body = get(f'/{coll}?page-size=2000&fields=id,name')
            rows = (body or {}).get('entities', [])
            spaced = [r for r in rows if ' ' in (first_value(r, 'name') or '')]
            print(f'{coll}: {st}, {len(rows)} rows, {len(spaced)} with a multi-word name')
            if spaced and not cases:
                cases.append((coll + '.name', coll, 'name', spaced, rows))
        parents = [r for r in req_rows if fn and first_value(r, 'father-name') == fn]
        if fn:
            cases.append(('requirements.father-name', 'requirements', 'father-name', parents, req_rows))

        # H1 on an ordinary field (2026-12-03): no NAME has a space, but a LOOKUP value does - requirement status
        # 'Not Completed' (probe 26). Compare each quote form with the group count ALM itself reports.
        st, body = get('/requirements/groups/status')
        groups = []
        for g in (body or {}).get('subLevel', []):   # {"subLevel":[{Name, Value, Expression, size, ..}]}
            v = g.get('Value')
            if v and ' ' in v:
                groups.append((v, g.get('size')))
        print(f'requirements/groups/status: HTTP {st}, {len(groups)} multi-word value(s)')
        for v, size in groups:
            print(f'--- requirements.status, a multi-word value ({len(v)} chars), group size {size}')
            for form, lit in (('"v"', f'"{v}"'), ('^v^', f'^{v}^'), ('v bare', v)):
                st2, n = count('requirements', 'status', lit)
                print(f'  {form:8} -> HTTP {st2}, TotalResults {n}')

        for label, coll, field, pool, rows in cases:
            if not pool:
                print(f'{label}: no multi-word sample - UNTESTED')
                continue
            v = first_value(pool[0], field)
            exact = sum(1 for r in rows if first_value(r, field) == v)
            print(f'--- {label} (sample has {len(v)} chars, backslash: {"\\" in v}; {exact} rows hold it)')
            for form, lit in (('"v"', f'"{v}"'), ('^v^', f'^{v}^'), ('"^v^"', f'"^{v}^"'), ('v bare', v)):
                st, n = count(coll, field, lit)
                print(f'  {form:8} -> HTTP {st}, TotalResults {n}')
        # H4: father-name is a SUBTREE filter over a backslash path. Take a folder under the root, count its
        # descendants by walking parent-id, and compare with {father-name[^<root>\<folder>^]}.
        st, body = get('/requirements?page-size=2000&fields=id,name,parent-id')
        allr = (body or {}).get('entities', [])
        par = {first_value(r, 'id'): first_value(r, 'parent-id') for r in allr}
        names = {first_value(r, 'id'): first_value(r, 'name') for r in allr}
        kids = {}
        for i, pid in par.items():
            kids.setdefault(pid, []).append(i)

        def below(i):
            out = []
            for k in kids.get(i, []):
                out += [k] + below(k)
            return out
        root = next((i for i, pid in par.items() if pid in ('-1', None)), None)

        def path_of(i):
            parts = []
            while i is not None and i in names:
                parts.append(names[i])
                i = par.get(i) if i != root else None
            return chr(92).join(reversed(parts))
        # A folder WITH grandchildren separates "direct children" from "whole subtree"; prefer the deepest subtree.
        deep = [k for k in par if k != root and any(kids.get(c) for c in kids.get(k, []))]
        folder = max(deep, key=lambda k: len(below(k)), default=None)
        if folder:
            n_children, n_below = len(kids.get(folder, [])), len(below(folder))
            path = path_of(folder)
            print(f'--- H4 folder with grandchildren, depth {path.count(chr(92))}: '
                  f'{n_children} children, {n_below} descendants')
            for form, lit in (('^path^', '^' + path + '^'), ('path bare', path),
                              ('^name^', '^' + names[folder] + '^'), ('^path/*^', '^' + path + chr(92) + '*^')):
                st, n = count('requirements', 'father-name', lit)
                print(f'  {form:10} -> HTTP {st}, TotalResults {n}')
        else:
            print('--- H4: no folder below the root has grandchildren - UNTESTED')
    finally:
        for m, u in (('DELETE', base + '/rest/site-session'), ('POST', base + '/authentication-point/logout')):
            try:
                op.open(urllib.request.Request(u, method=m, headers={'X-XSRF-TOKEN': xsrf}), timeout=30).read()
            except Exception:
                pass


if __name__ == '__main__':
    try:
        main()
    except Exception as e:  # never print a raw exception unmasked
        print('probe failed:', mask(repr(e)))
