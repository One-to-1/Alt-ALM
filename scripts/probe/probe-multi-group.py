"""Probe 47 - multi-level group-by (#157), read-only.

GETs only. Nothing is written. Sandbox only. Output is masked and ASCII-only.

api-ref names the endpoint `{collection}/groups/{groupsFields}` (plural) and its plain-JSON answer nests
`subLevel`, which suggests several fields in one request. UNVERIFIED until now. This checks, against
GROUND TRUTH counted from a full collection read:

  a. one field: groups/status (baseline - what the BFF does today)
  b. two fields, comma: groups/status,req-priority - nested? do sizes match the truth per pair?
  c. two fields, semicolon: groups/status;req-priority
  d. three fields: groups/status,req-priority,type-id
  e. does `query=` narrow group counts? groups/status?query={id[>300]} vs truth for that filter
  f. what a nested group's `Expression` looks like (is it the pair, or only its own level?)
  g. drill-in: does a filter built from each level's Expression (or Value) select exactly `size` rows?
     Including the empty-value group ALM labels `N/A`.

    python scripts/probe/probe-multi-group.py
"""
import collections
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

    def groups(spec, clause=None):
        url = f'{proj}/requirements/groups/{spec}'
        if clause:
            url += '?query=' + q(clause)
        st, raw = get(url)
        if st != 200:
            return st, None, ascii_repr(mask(raw))[:240].replace('\n', ' ')
        return st, json.loads(raw), None

    def flatten(node, path=()):
        """Leaf tuples -> size, walking subLevel."""
        out = {}
        for g in node.get('subLevel', []) or []:
            key = path + (g.get('Value'),)
            subs = g.get('subLevel') or []
            if subs:
                out.update(flatten(g, key))
            else:
                out[key] = g.get('size')
        return out

    def depth(node):
        subs = node.get('subLevel') or []
        return 0 if not subs else 1 + max(depth(s) for s in subs)

    print('SANDBOX, GETs only.\n')
    st, raw = get(f'{proj}/requirements?page-size=max&fields=id,status,req-priority,type-id')
    if st != 200:
        print('truth read failed', st)
        return 1
    rows = json.loads(raw).get('entities') or []
    print(f'ground truth: {len(rows)} requirements')

    def truth(fields, pred=lambda e: True):
        cnt = collections.Counter()
        for e in rows:
            if pred(e):
                cnt[tuple(field(e, f) or '' for f in fields)] += 1
        return cnt

    def compare(label, spec, fields, clause=None, pred=lambda e: True):
        st, body, err = groups(spec, clause)
        if body is None:
            print(f'{label}: groups/{spec}{" ?query=" + clause if clause else ""} -> HTTP {st} {err}')
            return None
        # ALM labels an empty value N/A (a); compare modulo that, which is the finding, not a fudge
        got = {tuple('' if v in (None, 'N/A') else v for v in k): s for k, s in flatten(body).items()}
        want = dict(truth(fields, pred))
        verdict = 'MATCH' if got == want else 'DIFFERS'
        print(f'{label}: groups/{spec}{" ?query=" + clause if clause else ""} -> depth {depth(body)}, '
              f'{len(got)} leaf groups, sum {sum(got.values())}; truth {len(want)} groups, '
              f'sum {sum(want.values())}; {verdict}')
        if verdict == 'DIFFERS':
            keys = sorted(set(got) | set(want), key=str)[:6]
            for k in keys:
                print(f'      {ascii_repr(k)}: got {got.get(k)} truth {want.get(k)}')
        return body

    compare('a ', 'status', ['status'])
    two = compare('b ', 'status,req-priority', ['status', 'req-priority'])
    compare('c ', 'status;req-priority', ['status', 'req-priority'])
    compare('d ', 'status,req-priority,type-id', ['status', 'req-priority', 'type-id'])
    compare('e ', 'status', ['status'], '{id[>300]}', lambda e: int(field(e, 'id') or 0) > 300)

    if two:
        top = (two.get('subLevel') or [None])[0]
        sub = ((top or {}).get('subLevel') or [None])[0]
        if top and sub:
            print(f"f : level-1 Expression {ascii_repr(top.get('Expression'))!s:.80} | "
                  f"level-2 Expression {ascii_repr(sub.get('Expression'))!s:.80} | level-2 keys {sorted(sub)}")

    def count(clause):
        st, raw = get(f'{proj}/requirements?page-size=max&fields=id&query=' + q(clause))
        return (len(json.loads(raw).get('entities') or []) if st == 200
                else f'HTTP {st} ' + ascii_repr(mask(raw))[:120].replace(chr(10), ' '))

    st, body, err = groups('status,type-id')
    if body is not None:
        for top in body.get('subLevel') or []:
            e1 = top.get('Expression')
            print(f"g1: {{status[{ascii_repr(e1)}]}} -> {count('{status[' + str(e1) + ']}')} rows; size {top.get('size')}"
                  f" (Value {ascii_repr(top.get('Value'))}, ReferenceValue {ascii_repr(top.get('ReferenceValue'))})")
            for sub in (top.get('subLevel') or [])[:2]:
                e2 = sub.get('Expression') or sub.get('Value')
                clause = '{status[' + str(e1) + ']; type-id[' + str(e2) + ']}'
                print(f"g2:   {clause} -> {count(clause)} rows; size {sub.get('size')}"
                      f" (sub Expression {ascii_repr(sub.get('Expression'))!r})")
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
