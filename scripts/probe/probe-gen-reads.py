"""Probe 42 - read-only answers the record generator (P4a) builds on.

GETs only. Nothing is written. Sandbox only. Output is masked and ASCII-only.

  a. GET customization/entities/test/types: empty, or the 18 types api-ref reports? AlmEntityType's
     javadoc says empty; api-ref L609 says 18. The generator validates a test subtype against this
     list only when it is non-empty.
  b. Is '*' a wildcard in {name[ALTALM*]}? Compared with a client-side prefix count over the same
     collection. Cleanup and resume find a run's records this way.
  c. Is a name filter case-sensitive? The same existing name, case-flipped.
  d. GET customization/users: the SHAPE (keys, count) - never a username.
  e. Does any used-lists item carry nested items (a tree-shaped list)?
  f. Q47: does ALM read a QUOTED single keyword ("NOT", "OR", "AND") as a literal? AlmQuery now
     quotes them (2026-11-30); this checks that quoting is what makes them literal.
  g. The tree roots by the {parent-id[-1]} rule (probe 15), re-checked: ids only.

    python scripts/probe/probe-gen-reads.py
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


def unwrap(body, *keys):
    """ALM wraps collections inconsistently: {"types": {"type": [...]}}, {"lists": [...]}, a bare list.
    Returns the first list found under any of the keys, one level of single-key nesting allowed."""
    if isinstance(body, list):
        return body
    for k in keys:
        v = body.get(k) if isinstance(body, dict) else None
        if isinstance(v, list):
            return v
        if isinstance(v, dict):
            for inner in v.values():
                if isinstance(inner, list):
                    return inner
    return []


def first_value(entity, name):
    for f in entity.get('Fields', []) or []:
        if f.get('Name') == name:
            vals = f.get('values') or []
            return vals[0].get('value') if vals else None
    return None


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

    def get(url):
        try:
            with op.open(urllib.request.Request(url, headers={'Accept': 'application/json'}),
                         timeout=120) as r:
                return r.status, r.read().decode('utf-8', 'replace')
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode('utf-8', 'replace')

    def short(text, n=200):
        return ascii_repr(mask(text))[:n].replace('\n', ' ')

    proj = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"
    q = probe_state.quote

    def names_where(collection, clause):
        st, raw = get(f'{proj}/{collection}?page-size=max&fields=id,name&query=' + q(clause))
        if st != 200:
            return st, None, short(raw)
        ents = json.loads(raw).get('entities') or []
        return st, [first_value(e, 'name') or '' for e in ents], None

    print('SANDBOX, GETs only.\n')

    # a. test types
    st, raw = get(f'{proj}/customization/entities/test/types')
    if st == 200:
        body = json.loads(raw)
        types = unwrap(body, 'types', 'Types')
        print(f'a. test types: HTTP 200, {len(types)} types')
        for t in types[:30]:
            print('     ' + ascii_repr(mask(f"id={t.get('id')} name={t.get('name')}")))
    else:
        print(f'a. test types: HTTP {st} {short(raw)}')

    # b. wildcard
    st, all_names, err = names_where('requirements', '{id[>0]}')
    if all_names is None:
        print(f'b. requirements read failed: HTTP {st} {err}')
        return 1
    client = [n for n in all_names if n.startswith('ALTALM')]
    st, wild, err = names_where('requirements', '{name[ALTALM*]}')
    print(f'b. wildcard: {{name[ALTALM*]}} -> {"HTTP " + str(st) + " " + str(err) if wild is None else len(wild)} rows;'
          f' client-side prefix count {len(client)} of {len(all_names)}')
    if wild is not None:
        print('     same set: ' + str(sorted(wild) == sorted(client)))

    # c. case sensitivity
    sample = next((n for n in client if re.fullmatch(r'[A-Za-z0-9-]+', n or '')), None)
    if sample:
        st, exact, _ = names_where('requirements', '{name[' + sample + ']}')
        st2, flipped, err = names_where('requirements', '{name[' + sample.swapcase() + ']}')
        print(f'c. exact name -> {len(exact or [])} row(s); case-flipped -> '
              f'{"HTTP " + str(st2) + " " + str(err) if flipped is None else len(flipped)} row(s)')
    else:
        print('c. skipped: no ALTALM-* requirement with a plain name to test against')

    # d. users shape
    st, raw = get(f'{proj}/customization/users')
    if st == 200:
        body = json.loads(raw)
        top = sorted(body.keys()) if isinstance(body, dict) else type(body).__name__
        users = unwrap(body, 'users', 'Users')
        keys = sorted(users[0].keys()) if users and isinstance(users[0], dict) else []
        print(f'd. users: HTTP 200, top-level keys {top}, {len(users)} users, user keys {keys}')
    else:
        print(f'd. users: HTTP {st} {short(raw)}')

    # e. nested list items
    st, raw = get(f'{proj}/customization/used-lists')
    if st == 200:
        body = json.loads(raw)
        lists = unwrap(body, 'lists', 'Lists')
        nested = 0
        for lst in lists:
            for item in (lst.get('Items') or lst.get('items') or []):
                if item.get('Items') or item.get('items'):
                    nested += 1
        print(f'e. used-lists: {len(lists)} lists; items with nested items: {nested}')
    else:
        print(f'e. used-lists: HTTP {st} {short(raw)}')

    # f. quoted single keywords (Q47)
    for kw in ('NOT', 'OR', 'AND'):
        st_q, rows_q, err_q = names_where('requirements', '{name["' + kw + '"]}')
        st_u, rows_u, err_u = names_where('requirements', '{name[' + kw + ']}')
        fmt = lambda st, rows, err: (f'HTTP {st} {err}' if rows is None else f'{len(rows)} rows')
        print(f'f. {kw}: quoted -> {fmt(st_q, rows_q, err_q)}; unquoted -> {fmt(st_u, rows_u, err_u)}'
              f' (collection has {len(all_names)}; a literal match should be 0)')

    # g. roots
    for coll in ('requirements', 'test-folders', 'release-folders', 'test-set-folders'):
        st, raw = get(f'{proj}/{coll}?fields=id,name&query=' + q('{parent-id[-1]}'))
        ids = [first_value(e, 'id') for e in json.loads(raw).get('entities') or []] if st == 200 else f'HTTP {st}'
        print(f'g. root of {coll} by parent-id[-1]: {ids}')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
