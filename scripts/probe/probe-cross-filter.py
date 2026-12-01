"""Probe 45 - cross-filters (#155), read-only.

GETs only. Nothing is written. Sandbox only. Output is masked and ASCII-only.

api-ref 4.2 says `<alias>.<field>[cond]` filters one entity by a related one, with the alias taken
from relation metadata (TargetAliases, `Unique: true`), and that `<alias>.inclusive-filter[false]`
inverts it. All of that is [docs-research]. This checks it against GROUND TRUTH read from the link
tables themselves:

  a. requirements by covering test: {test.id[T]} and {connected-to-test.id[T]} vs requirement-coverages
  b. the same with a name wildcard: {test.name[<prefix>*]}
  c. tests by covered requirement: {requirement.id[R]} vs requirement-coverages
  d. exclusion: {test.id[T]; test.inclusive-filter[false]} vs (all requirements - covered by T)
  e. own filter AND cross filter: {id[>0]; test.id[T]}
  f. a NON-unique alias (requirement->requirement `requirement`): error, or a silent answer?
  g. defects by linked requirement: {requirement.id[R]} vs defect-links (if the sandbox has any)

    python scripts/probe/probe-cross-filter.py
"""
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
MASK = []


def mask(s):
    out = str(s)
    for t in MASK:
        if t:
            out = re.sub(re.escape(t), 'REDACTED', out, flags=re.I)
    return out


def ascii_repr(s):
    return str(s).encode('ascii', 'backslashreplace').decode('ascii')


def field(entity, name):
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
    proj = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"
    q = probe_state.quote

    def get(url):
        try:
            with op.open(urllib.request.Request(url, headers={'Accept': 'application/json'}), timeout=120) as r:
                return r.status, r.read().decode('utf-8', 'replace')
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode('utf-8', 'replace')

    def rows(collection, fields, clause=None):
        url = f'{proj}/{collection}?page-size=max&fields={fields}'
        if clause:
            url += '&query=' + q(clause)
        st, raw = get(url)
        if st != 200:
            return st, None, ascii_repr(mask(raw))[:220].replace('\n', ' ')
        return st, json.loads(raw).get('entities') or [], None

    def ids(collection, clause):
        st, ents, err = rows(collection, 'id', clause)
        return (st, None, err) if ents is None else (st, {field(e, 'id') for e in ents}, None)

    def check(label, collection, clause, truth):
        st, got, err = ids(collection, clause)
        if got is None:
            print(f'{label}: {clause} -> HTTP {st} {err}')
            return
        verdict = 'MATCH' if got == truth else f'DIFFERS (missing {len(truth - got)}, extra {len(got - truth)})'
        print(f'{label}: {clause} -> {len(got)} rows; truth {len(truth)}; {verdict}')

    print('SANDBOX, GETs only.\n')

    st, cov, err = rows('requirement-coverages', 'id,requirement-id,test-id')
    if cov is None:
        print(f'coverage read failed: HTTP {st} {err}')
        return 1
    pairs = {(field(e, 'requirement-id'), field(e, 'test-id')) for e in cov}
    print(f'ground truth: {len(pairs)} coverage pairs')
    st, reqs, _ = ids('requirements', '{id[>0]}')
    print(f'              {len(reqs)} requirements (id > 0)')
    if not pairs:
        print('no coverage in the sandbox - a..e cannot be checked without a write; stopping there')
    else:
        by_test = {}
        by_req = {}
        for r, t in pairs:
            by_test.setdefault(t, set()).add(r)
            by_req.setdefault(r, set()).add(t)
        t = max(by_test, key=lambda k: len(by_test[k]))
        r = max(by_req, key=lambda k: len(by_req[k]))
        print(f'              chosen test {t} (covers {len(by_test[t])}), requirement {r} (covered by {len(by_req[r])})\n')

        check('a1', 'requirements', '{test.id[' + t + ']}', by_test[t])
        check('a2', 'requirements', '{connected-to-test.id[' + t + ']}', by_test[t])

        st, tests, _ = rows('tests', 'id,name', '{id[' + t + ']}')
        tname = field(tests[0], 'name') if tests else ''
        prefix = re.match(r'[A-Za-z0-9]+', tname or '')
        if prefix:
            st, all_tests, _ = rows('tests', 'id,name')
            match_ids = {field(e, 'id') for e in all_tests if (field(e, 'name') or '').upper().startswith(prefix.group(0).upper())}
            truth_b = {rq for rq, tt in pairs if tt in match_ids}
            check('b ', 'requirements', '{test.name[' + prefix.group(0) + '*]}', truth_b)

        check('c ', 'tests', '{requirement.id[' + r + ']}', by_req[r])
        check('d ', 'requirements', '{id[>0]; test.id[' + t + ']; test.inclusive-filter[false]}', reqs - by_test[t])
        check('e ', 'requirements', '{id[>0]; test.id[' + t + ']}', by_test[t] & reqs)

    # f. a non-unique alias: `requirement` names two requirement->requirement relations' targets
    any_req = next(iter(reqs - {'0'}), None) if reqs else None
    if any_req:
        st, got, err = ids('requirements', '{requirement.id[' + any_req + ']}')
        print(f'f : {{requirement.id[{any_req}]}} on requirements -> '
              + (f'HTTP {st} {err}' if got is None else f'HTTP 200, {len(got)} rows (no error)'))

    st, dl, err = rows('defect-links', 'id,first-endpoint-id,second-endpoint-id,second-endpoint-type')
    if dl is None:
        print(f'g : defect-links read failed: HTTP {st} {err}')
    else:
        to_req = {}
        for e in dl:
            if field(e, 'second-endpoint-type') == 'requirement':
                to_req.setdefault(field(e, 'second-endpoint-id'), set()).add(field(e, 'first-endpoint-id'))
        if not to_req:
            print(f'g : no defect->requirement links in the sandbox ({len(dl)} defect-links in all); not checked')
        else:
            rq = max(to_req, key=lambda k: len(to_req[k]))
            check('g ', 'defects', '{requirement.id[' + rq + ']}', to_req[rq])
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
