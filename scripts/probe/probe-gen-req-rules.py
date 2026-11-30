"""Probe 43b - follow-up to probe 43: rule or flake?

Probe 43 left two answers that a single attempt cannot tell apart from intermittency:

  a. A Functional (type 3) parent REFUSED a type-0 (Undefined) child with an opaque 500
     `General Error`, committed nothing - and accepted a Functional child. Is there a parent/child
     type rule, or was that one 500 a flake? Every parent-type x child-type pair, repeated.
  b. The FIRST req-trace A->B was a no-commit 500 `General Error`; the identical A->B later
     committed. Repeat fresh pairs to measure, and re-send a true duplicate (probe 38 said
     `These requirements are already traced`).

WRITES. Sandbox only. ALTALM-PROBE-<timestamp> names, KEPT, diff-attributed. ASCII, masked.

    python scripts/probe/probe-gen-req-rules.py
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


def mask(s):
    out = str(s)
    for t in MASK:
        if t:
            out = re.sub(re.escape(t), 'REDACTED', out, flags=re.I)
    return out


def first_value(entity, name):
    for f in entity.get('Fields', []) or []:
        if f.get('Name') == name:
            vals = f.get('values') or []
            return vals[0].get('value') if vals else None
    return None


def body(entity_type, fields):  # fields already in AlmEntityBody order
    return json.dumps({'Fields': [{'Name': k, 'values': [{'value': v}]} for k, v in fields],
                       'Type': entity_type}).encode()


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

    def call(method, url, data=None):
        h = {'Accept': 'application/json'}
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

    def title(raw):
        try:
            j = json.loads(raw)
            return mask(f"{j.get('Id')}: {j.get('Title')}")[:90]
        except ValueError:
            return mask(raw[:90])

    proj = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"
    q = probe_state.quote

    def create(collection, entity, fields):
        st, raw = call('POST', f'{proj}/{collection}', body(entity, fields))
        rid = first_value(json.loads(raw), 'id') if st in (200, 201) else None
        return st, rid, raw

    def by_name(name):
        st, txt = call_text('GET', f'{proj}/requirements?page-size=5&query=' + q('{name["' + name + '"]}'))
        return len(json.loads(txt).get('entities') or []) if st == 200 else f'HTTP {st}'

    def traces_from(rid):
        st, txt = call_text('GET', f'{proj}/req-traces?page-size=50&query=' + q('{from-req-id[' + rid + ']}'))
        return [first_value(e, 'to-req-id') for e in json.loads(txt).get('entities') or []] if st == 200 else f'HTTP {st}'

    watched = ('requirements',)
    before = probe_state.snapshot(call_text, proj, watched)
    print(f'SANDBOX. prefix {PREFIX}')
    try:
        st, txt = call_text('GET', f'{proj}/customization/entities/requirement/types')
        types = [(t['id'], t.get('name'), t.get('has-direct-coverage')) for t in json.loads(txt)['types']]
        ids = [t[0] for t in types]

        # ---- a: every parent type x child type, twice ----------------------------------------
        print('\n-- a. child type (columns) under parent type (rows); 2 attempts each; '
              '. = 201, X = refused (and committed nothing), ! = refused but committed')
        print('   parent\\child ' + ' '.join(f'{i:>3}' for i in ids))
        errors = set()
        for pid, pname, cov in types:
            st, parent, raw = create('requirements', 'requirement',
                                     [('name', f'{PREFIX}-P{pid}'), ('parent-id', '0'), ('type-id', pid)])
            if not parent:
                print(f'   {pid:>3} parent HTTP {st} {title(raw)}')
                continue
            cells = []
            for cid in ids:
                marks = ''
                for n in (1, 2):
                    nm = f'{PREFIX}-P{pid}-C{cid}-{n}'
                    st, rid, raw = create('requirements', 'requirement',
                                          [('name', nm), ('parent-id', parent), ('type-id', cid)])
                    if rid:
                        marks += '.'
                    else:
                        errors.add(title(raw))
                        marks += '!' if by_name(nm) else 'X'
                cells.append(f'{marks:>3}')
            print(f'   {pid:>3} {str(pname)[:10]:10} cov={cov} ' + ' '.join(cells))
        print(f'   refusal titles seen: {sorted(errors)}')

        # ---- b: req-traces on fresh pairs ----------------------------------------------------
        print('\n-- b. req-traces: 6 fresh pairs (first trace each), then one true duplicate')
        results = []
        pair = None
        for n in range(6):
            _, a, _ = create('requirements', 'requirement',
                             [('name', f'{PREFIX}-TA{n}'), ('parent-id', '0'), ('type-id', '3')])
            _, b, _ = create('requirements', 'requirement',
                             [('name', f'{PREFIX}-TB{n}'), ('parent-id', '0'), ('type-id', '3')])
            st, rid, raw = create('req-traces', 'req-trace', [('from-req-id', a), ('to-req-id', b)])
            committed = traces_from(a)
            results.append(st)
            print(f'   pair {n}: HTTP {st}' + ('' if rid else f' {title(raw)}') + f'  stored A->: {len(committed) if isinstance(committed, list) else committed}')
            if rid and pair is None:
                pair = (a, b)
        if pair:
            a, b = pair
            st, rid, raw = create('req-traces', 'req-trace', [('from-req-id', a), ('to-req-id', b)])
            print(f'   duplicate A->B: HTTP {st}' + ('' if rid else f' {title(raw)}')
                  + f'  stored A->: {traces_from(a)}')
            st, rid, raw = create('req-traces', 'req-trace', [('from-req-id', b), ('to-req-id', b)])
            print(f'   self B->B: HTTP {st}' + ('' if rid else f' {title(raw)}'))
        print(f'   first-attempt statuses: {results}')
    finally:
        after = probe_state.snapshot(call_text, proj, watched)
        rep = probe_state.diff(before, after)
        print('\n-- what this run changed: '
              + ', '.join(f"{k}: +{len(v['added'])} ~{len(v['modified'])} -{len(v['removed'])}"
                          for k, v in rep.items()))
        call('DELETE', base + '/rest/site-session')
        call('POST', base + '/authentication-point/logout')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
