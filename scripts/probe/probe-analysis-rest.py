"""Probe 61 - Analysis View and Dashboard View over REST: are analysis-items / analysis-item-folders /
dashboard-folders / dashboard-pages readable, and in what shape? (P6 #124/#125, 2026-12-03)

The OTA census (probe 60) found 79 analysis items and 21 dashboard folders in the sandbox. The resource list names
these as REST collections, so REST comes first (documented REST before the OTA fallback). This reads each collection
once and prints status, TotalResults and FIELD NAMES only - plus, for analysis items, the distinct values of the
type-like fields (sub-type / type) as counts, never names or content.

READ-ONLY. Sandbox only. Output masked, ASCII.

    python scripts/probe/probe-analysis-rest.py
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

    try:
        for coll in ('analysis-item-folders', 'analysis-items', 'dashboard-folders', 'dashboard-pages'):
            st, body = get(f'/{coll}?page-size=2000')
            rows = (body or {}).get('entities', []) if isinstance(body, dict) else []
            names = sorted({f.get('Name') for r in rows for f in (r.get('Fields') or [])})
            print(f'{coll}: HTTP {st}, TotalResults={(body or {}).get("TotalResults") if isinstance(body, dict) else None}, '
                  f'rows={len(rows)}')
            print('   fields:', mask(', '.join(n for n in names if n)))
            for fld in ('sub-type', 'type', 'module', 'is-public', 'layout-version', 'parent-id'):
                vals = [first_value(r, fld) for r in rows]
                if any(v is not None for v in vals):
                    hist = {}
                    for v in vals:
                        hist[v] = hist.get(v, 0) + 1
                    shown = {(k if fld in ('sub-type', 'type', 'module', 'is-public', 'layout-version') else 'id'): n
                             for k, n in hist.items()} if fld != 'parent-id' else {'distinct parents': len(hist)}
                    print(f'   {fld}:', mask(json.dumps(shown, default=str)))
        st, _ = get('/analysis-items/1?alt=application/json')
        print('member read analysis-items/{first}: see below')
        st, body = get('/analysis-items?page-size=1')
        first = (body or {}).get('entities', [{}])[0] if isinstance(body, dict) and body.get('entities') else {}
        fid = first_value(first, 'id')
        if fid:
            for alt in ('', '?alt=application/json'):
                st2, b2 = get(f'/analysis-items/{fid}{alt}')
                print(f'   GET analysis-items/<first>{alt}: HTTP {st2}')
    finally:
        try:
            op.open(urllib.request.Request(base + '/rest/site-session', method='DELETE', headers={'X-XSRF-TOKEN': xsrf}),
                    timeout=30).read()
        except Exception:
            pass
        try:
            op.open(urllib.request.Request(base + '/authentication-point/logout', method='POST', data=b'',
                                           headers={'X-XSRF-TOKEN': xsrf}), timeout=30).read()
        except Exception:
            pass


if __name__ == '__main__':
    main()
