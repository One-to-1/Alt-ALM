"""Live check for #18 (risk-based testing Analyze) through the running BFF. SANDBOX WRITES.

Builds, directly in ALM, a small tree under the requirements root:

    ALTALM-PROBE-<ts>-RBT        Folder  (an analysis requirement)
      ├─ ...-A   Functional  custom BC B / FP 2 / FC 2
      ├─ ...-SUB Folder      (a nested analysis requirement, walked through)
      │    └─ ...-B  Functional  custom BC A / FP 1 / FC 1, custom results 3-Basic / 4 h
      └─ ...-C   Functional  nothing assessed            -> reported, not written

then asks the BFF to preview and apply the analysis on the top folder, and reads every result back from
ALM itself. Expected from the sandbox policy (probe 12): A -> risk B, 2-Partial, 15 x 66 % = 9.9 -> 10 whole hours;
B -> custom 3-Basic 4 h (whole hours: ALM refuses 4.5); C -> not assessed. Records are KEPT (user, 2026-08-20); a before/after
snapshot attributes every change.

    python scripts/probe/live/rbt_analysis_live.py            (BFF on :8080 with alt-alm.rbt.policy-dir set)
"""
import datetime
import http.cookiejar
import json
import pathlib
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
import probe_state  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parents[3]
SECRETS = ROOT / 'Secrets' / 'ALM_API_credentials.json'
BFF = 'http://localhost:8080'
PREFIX = 'ALTALM-PROBE-' + datetime.datetime.now().strftime('%Y%m%d-%H%M%S') + '-RBT'
MASK = []


def mask(s):
    out = str(s)
    for t in MASK:
        if t:
            out = re.sub(re.escape(t), 'REDACTED', out, flags=re.I)
    return out.encode('ascii', 'backslashreplace').decode('ascii')


def main():
    c = json.loads(SECRETS.read_text(encoding='utf-8'))
    base = str(c['alm_adress']).strip().rstrip('/')
    base += '' if base.endswith('/qcbin') else '/qcbin'
    MASK.extend([c['api_key'], c['api_secret'], c['domain'], c['project'], urllib.parse.urlparse(base).netloc])
    project = urllib.parse.quote(f"{c['domain']}/{c['project']}")

    jar = http.cookiejar.CookieJar()
    op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
    op.open(urllib.request.Request(base + '/rest/oauth2/login', data=json.dumps(
        {'clientId': c['api_key'], 'secret': c['api_secret']}).encode(),
        headers={'Content-Type': 'application/json'})).read()
    xsrf = next(k.value for k in jar if k.name == 'XSRF-TOKEN')
    proj = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"

    def call(method, url, body=None):
        h = {'Accept': 'application/json'}
        if method != 'GET':
            h['X-XSRF-TOKEN'] = xsrf
        if body is not None:
            h['Content-Type'] = 'application/json'
        try:
            with op.open(urllib.request.Request(url, data=body, headers=h, method=method)) as r:
                return r.status, r.read().decode('utf-8', 'replace')
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode('utf-8', 'replace')

    def bff(method, path):
        req = urllib.request.Request(BFF + path, method=method,
                                     headers={'Accept': 'application/json', 'Origin': BFF})
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode('utf-8', 'replace')

    def first(e, n):
        for f in e.get('Fields', []):
            if f['Name'] == n:
                return (f.get('values') or [{}])[0].get('value')

    def create(name, parent, type_id, extra=()):
        fields = [('name', name), ('parent-id', parent), ('type-id', type_id)] + list(extra)
        body = json.dumps({'Fields': [{'Name': n, 'values': [{'value': v}]} for n, v in fields],
                           'Type': 'requirement'}).encode()
        st, t = call('POST', f'{proj}/requirements', body)
        if st not in (200, 201):
            raise SystemExit(f'create {name}: HTTP {st} {mask(t)[:200]}')
        return first(json.loads(t), 'id')

    def custom(bi, fp, fc):
        return [('rbt-use-custom-bsns-impact', 'Y'), ('rbt-custom-bsns-impact', bi),
                ('rbt-use-custom-fail-prob', 'Y'), ('rbt-custom-fail-prob', fp),
                ('rbt-use-custom-func-cmplx', 'Y'), ('rbt-custom-func-cmplx', fc)]

    print(f'SANDBOX. {PREFIX}\n')
    before = probe_state.snapshot(call, proj, ('requirements',))

    top = create(PREFIX, '0', '1')
    a = create(PREFIX + '-A', top, '3')
    sub = create(PREFIX + '-SUB', top, '1')
    b = create(PREFIX + '-B', sub, '3')
    cc = create(PREFIX + '-C', top, '3')
    # risk inputs as a PUT, like the Risk tab: probe 48 showed ALM computes effective values on write
    for rid, extra in ((a, custom('B', '2', '2')),
                       (b, custom('A', '1', '1') + [('rbt-use-custom-tl-and-te', 'Y'),
                                                    ('rbt-custom-testing-level', '3-Basic'),
                                                    ('rbt-custom-testing-hours', '4')])):
        st, t = call('PUT', f'{proj}/requirements/{rid}', json.dumps(
            {'Fields': [{'Name': n, 'values': [{'value': v}]} for n, v in extra], 'Type': 'requirement'}).encode())
        print(f'set risk inputs on {rid}: HTTP {st}')

    st, preview = bff('GET', f'/api/rbt/requirements/{top}/analysis?project={project}')
    print(f'\npreview HTTP {st}: available={preview.get("available") if isinstance(preview, dict) else preview}')
    if isinstance(preview, dict) and preview.get('result'):
        r = preview['result']
        for row in r['rows']:
            print(f"   {row['id']}: {row['status']:12} risk={row['risk']} level={row['testingLevel']} "
                  f"hours={row['testingHours']} (exact {row['exactHours']}) custom={row['custom']} {row['note'] or ''}")
        print(f"   analyzed {r['analyzed']}, not assessed {r['notAssessed']}, total {r['requiredTestingHours']} h")
    st, refused = bff('GET', f'/api/rbt/requirements/{a}/analysis?project={project}')
    print(f'preview on an ASSESSMENT requirement: available={refused.get("available")} '
          f'reason="{mask(refused.get("unavailableReason"))[:70]}..."')

    st, applied = bff('POST', f'/api/records/requirements/{top}/rbt-analysis?project={project}')
    print(f'\napply HTTP {st}: ' + ', '.join(f"{w['id']}={w['outcome']}" for w in applied.get('writes', [])))

    print('\nread back from ALM:')
    fields = 'id,rbt-testing-level,rbt-testing-hours,rbt-last-analysis-date,rbt-analysis-parent-req-id,rbt-effective-risk'
    for rid in (a, b, cc, top):
        st, t = call('GET', f'{proj}/requirements?query={probe_state.quote("{id[" + rid + "]}")}&fields={fields}')
        e = json.loads(t)['entities'][0]
        print(f'   {rid}: ' + ', '.join(f"{n.replace('rbt-', '')}={first(e, n)}" for n in fields.split(',')[1:]))

    after = probe_state.snapshot(call, proj, ('requirements',))
    probe_state.print_diff(probe_state.diff(before, after), before, after, mask)
    call('DELETE', base + '/rest/site-session')
    call('POST', base + '/authentication-point/logout')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
