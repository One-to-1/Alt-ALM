"""Probe 48 - which rbt-* (risk-based testing) fields REST will actually store (#17-19).

Metadata marks the user's override fields editable (`rbt-custom-*`, `rbt-use-custom-*`,
`rbt-rnd-estim-effort-hours`, `rbt-ignore-in-analysis`) and the computed results NOT editable
(`rbt-risk`, `rbt-testing-level`, `rbt-testing-hours`, `rbt-effective-*`, `rbt-bsns-impact`,
`rbt-last-analysis-date`). Metadata has lied about writes before (probe 9), and Alt-ALM's Analyze can
only SAVE its results if the result fields take a write. So every field is tried, one PUT each, and
judged on the READ-BACK, never the status (probe 30: a 200 can store something else).

Hypotheses:
  H1 the override fields store what is sent.
  H2 the computed fields refuse a write OR silently ignore it (the read-back is unchanged).
  H3 nothing server-side recomputes: setting overrides does not move `rbt-effective-*` (REST
     bypasses workflow; whether RBT recalculation is workflow or core is UNVERIFIED).

WRITES. Sandbox only. One new requirement named ALTALM-PROBE-<timestamp>-RBT, KEPT (user, 2026-08-20).
Before/after snapshot attributes every change. Output masked, ASCII-only.

    python scripts/probe/probe-rbt-fields.py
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
WATCHED = ('requirements',)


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
    print(f'SANDBOX. prefix {PREFIX}\n')
    before = probe_state.snapshot(call, proj, WATCHED)

    code, txt = call('GET', f'{proj}/customization/entities/requirement/fields')
    rbt = [f['name'] for f in json.loads(txt).get('Fields', {}).get('Field', [])
           if f.get('name', '').startswith('rbt-') and f.get('type') != 'Memo']
    print(f'{len(rbt)} non-memo rbt-* fields\n')

    # a Functional requirement under the root (0): the type RBT assesses, not a folder
    code, txt = call('GET', f'{proj}/customization/entities/requirement/types')
    raw = json.loads(txt).get('types')
    types = raw if isinstance(raw, list) else (raw or {}).get('type', [])
    tid = next((str(t.get('id')) for t in types if str(t.get('name', '')).lower() == 'functional'), None)
    print(f'functional type-id: {tid}')
    body = json.dumps({'Fields': [{'Name': n, 'values': [{'value': v}]} for n, v in
                                  (('name', PREFIX + '-RBT'), ('parent-id', '0'), ('type-id', tid))],
                       'Type': 'requirement'}).encode()
    code, txt = call('POST', f'{proj}/requirements', body)
    if code not in (200, 201):
        print(f'create HTTP {code}: {mask(txt)[:200]}')
        return 1
    req = first_value(json.loads(txt), 'id')
    print(f'created requirement {req}\n')

    def read():
        st, t = call('GET', f'{proj}/requirements?query={probe_state.quote("{id[" + req + "]}")}'
                            f'&fields={",".join(rbt)}')
        e = (json.loads(t).get('entities') or [{}])[0]
        return {n: first_value(e, n) for n in rbt}

    state = read()

    def put(label, pairs):
        nonlocal state
        body = json.dumps({'Fields': [{'Name': n, 'values': [{'value': v}]} for n, v in pairs],
                           'Type': 'requirement'}).encode()
        st, t = call('PUT', f'{proj}/requirements/{req}', body)
        now = read()
        sent = {n: v for n, v in pairs}
        stored = ', '.join(f'{n}={"STORED" if str(now.get(n)) == str(v) else "NOT stored (" + str(now.get(n)) + ")"}'
                           for n, v in pairs)
        moved = {n: (state.get(n), now.get(n)) for n in rbt if state.get(n) != now.get(n) and n not in sent}
        err = '' if st in (200, 201) else '  ' + mask(json.loads(t).get('Title', t) if t.startswith('{') else t)[:140]
        print(f'{label}: HTTP {st}{err}\n    {stored}')
        if moved:
            print(f'    ALSO moved (not sent): {moved}')
        state = now

    today = datetime.date.today().isoformat()
    put('A override business criticality', [('rbt-use-custom-bsns-impact', 'Y'), ('rbt-custom-bsns-impact', 'A')])
    put('B override failure probability', [('rbt-use-custom-fail-prob', 'Y'), ('rbt-custom-fail-prob', '1')])
    put('C override functional complexity', [('rbt-use-custom-func-cmplx', 'Y'), ('rbt-custom-func-cmplx', '2')])
    put('D override risk', [('rbt-use-custom-risk', 'Y'), ('rbt-custom-risk', 'A')])
    put('E override results', [('rbt-use-custom-tl-and-te', 'Y'), ('rbt-custom-testing-level', '2-Partial'),
                               ('rbt-custom-testing-hours', '10')])
    put('F estimated RnD effort', [('rbt-rnd-estim-effort-hours', '40')])
    put('G computed: business criticality', [('rbt-bsns-impact', 'B')])
    put('H computed: failure probability', [('rbt-fail-prob', '2')])
    put('I computed: functional complexity', [('rbt-func-cmplx', '3')])
    put('J computed: risk', [('rbt-risk', 'B')])
    put('K computed: effective risk', [('rbt-effective-risk', 'C')])
    put('L computed: testing level', [('rbt-testing-level', '3-Basic')])
    put('M computed: testing hours', [('rbt-testing-hours', '6')])
    put('N computed: last analysis date', [('rbt-last-analysis-date', today)])
    put('O exclude from analysis', [('rbt-ignore-in-analysis', 'Y')])
    put('P use-custom back to N (does the custom value survive?)', [('rbt-use-custom-bsns-impact', 'N')])

    print('\nfinal rbt-* state (non-memo):')
    for n in rbt:
        print(f'    {n:34} {state.get(n)}')

    after = probe_state.snapshot(call, proj, WATCHED)
    report = probe_state.diff(before, after)
    probe_state.print_diff(report, before, after, mask)
    print(f'\nkept: requirements/{req}')
    call('DELETE', base + '/rest/site-session')
    call('POST', base + '/authentication-point/logout')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
