"""Probe 58 - does deleting a record delete its attachments? (generator ATTACHED images design, 2026-12-03)

The design in data-generator-spec.md section 6 needs this for cleanup. SANDBOX ONLY: one ALTALM-* defect (required
fields copied from a generator-made sandbox defect), one small text attachment, then DELETE the defect - deletion is
the subject here, as in probe 51 - and look for the attachment by parent, then by id. Masked, ASCII.

  python scripts/probe/probe-attachment-cascade.py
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
                                   data=json.dumps({'clientId': c['api_key'], 'secret': c['api_secret']}).encode(),
                                   headers={'Content-Type': 'application/json'})).read()
    xsrf = next((k.value for k in jar if k.name == 'XSRF-TOKEN'), '')
    rest = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"

    def call(method, path, data=None, headers=None):
        h = {'Accept': 'application/json', 'X-XSRF-TOKEN': xsrf}
        h.update(headers or {})
        try:
            with op.open(urllib.request.Request(rest + path, data=data, method=method, headers=h), timeout=60) as r:
                return r.status, r.read().decode('utf-8', 'replace')
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode('utf-8', 'replace')

    def fv(e, n):
        return next(((f.get('values') or [{}])[0].get('value') for f in e['Fields'] if f['Name'] == n), None)

    def err(text):
        try:
            j = json.loads(text)
            return f"{j.get('Id')}: {j.get('Title')}"
        except Exception:
            return text[:120]

    try:
        st, text = call('GET', '/customization/entities/defect/fields?required=true')
        fl = json.loads(text).get('Fields', {})
        fl = fl.get('Field', []) if isinstance(fl, dict) else fl
        required = [{k.lower(): v for k, v in f.items()}.get('name') for f in fl
                    if {k.lower(): v for k, v in f.items()}.get('required')]
        print(f'defect required fields: HTTP {st}, {sorted(required)}')
        q = urllib.parse.quote('{name[ALTALM-GEN*]}', safe='')
        st, text = call('GET', f'/defects?page-size=1&query={q}')
        src = (json.loads(text).get('entities') or [None])[0] if st == 200 else None
        if not src:
            print('no generator-made sandbox defect to copy required fields from - stopping')
            return
        fields = [{'Name': 'name', 'values': [{'value': 'ALTALM-PROBE58-cascade'}]}]
        for n in sorted(set(required) - {'name', 'id'}):
            v = fv(src, n)
            if v not in (None, ''):
                fields.append({'Name': n, 'values': [{'value': v}]})
        st, text = call('POST', '/defects', json.dumps({'Fields': fields, 'Type': 'defect'}).encode(),
                        {'Content-Type': 'application/json'})
        print(f'--- create defect: HTTP {st} {"" if st < 300 else err(text)}')
        if st >= 300:
            return
        did = fv(json.loads(text), 'id')
        st, text = call('POST', f'/defects/{did}/attachments', b'probe 58 cascade check\n',
                        {'Content-Type': 'application/octet-stream', 'Slug': 'ALTALM-PROBE58.txt'})
        print(f'--- upload attachment: HTTP {st} {"" if st < 300 else err(text)}')
        aid = fv(json.loads(text), 'id') if st < 300 else None
        st, text = call('GET', f'/defects/{did}/attachments')
        print(f'--- attachments of the defect before delete: HTTP {st}, {len(json.loads(text).get("entities", []))}')
        st, text = call('DELETE', f'/defects/{did}')
        print(f'--- DELETE defect: HTTP {st} {"" if st < 300 else err(text)}')
        q = urllib.parse.quote(f'{{parent-id[{did}];parent-type[defect]}}', safe='')
        st, text = call('GET', f'/attachments?query={q}')
        n = len(json.loads(text).get('entities', [])) if st == 200 else None
        print(f'--- attachments by parent after delete: HTTP {st}, {n}')
        if aid:
            st, text = call('GET', f'/attachments/{aid}')
            print(f'--- the attachment by id after delete: HTTP {st} {"" if st < 300 else err(text)}')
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
