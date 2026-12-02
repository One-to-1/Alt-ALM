"""Probe 52 - does ALM re-encode an uploaded IMAGE? (P5 phase-start, `IMAGE_COMPRESSION_LEVEL`, 2026-12-02)

ALM 25.1 added an `IMAGE_COMPRESSION_LEVEL` site parameter. If it applies to uploads, an image embedded in a
memo (ref-subtype=1) would come back as DIFFERENT bytes, and the P5 generator's image strategy could not
compare bytes. Probe 35 already showed a 1x1 PNG round-trips byte-identical; this asks the cases that a
compression setting would actually touch:

  H1  a large photographic JPEG (quality 95, ~hundreds of KB) round-trips byte-identical, ref-subtype=1
  H2  a large noisy PNG round-trips byte-identical, ref-subtype=1
  H3  the same JPEG as an ORDINARY attachment (ref-subtype=0) - control

Judged on sha256 of the downloaded bytes (Accept: application/octet-stream, by id - probe 35/36).

WRITES. Sandbox only: one ALTALM-PROBE-<timestamp> requirement with three attachments, KEPT (user, 2026-08-20).
Output masked, ASCII.

    python scripts/probe/probe-image-roundtrip.py
"""
import datetime
import io
import random
import hashlib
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

WATCHED = ('requirements',)
MASK = []
created = []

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


def images():
    from PIL import Image
    rnd = random.Random(52)
    w, h = 900, 700
    img = Image.new('RGB', (w, h))
    px = img.load()
    for y in range(h):
        for x in range(w):
            # a gradient with noise: photographic enough that any re-encode changes the bytes
            px[x, y] = ((x * 255 // w + rnd.randint(-30, 30)) % 256, (y * 255 // h + rnd.randint(-30, 30)) % 256,
                        rnd.randint(0, 255))
    jpg, png = io.BytesIO(), io.BytesIO()
    img.save(jpg, 'JPEG', quality=95)
    img.save(png, 'PNG')
    return jpg.getvalue(), png.getvalue()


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

    def call(method, url, body=None, ctype=None, accept='application/json'):
        """Returns (status, headers, raw bytes). Bytes, not text - this probe is about binary."""
        h = {'Accept': accept}
        if method != 'GET':
            h['X-XSRF-TOKEN'] = xsrf
        if ctype:
            h['Content-Type'] = ctype
        try:
            with op.open(urllib.request.Request(url, data=body, headers=h, method=method)) as r:
                return r.status, dict(r.headers), r.read()
        except urllib.error.HTTPError as e:
            return e.code, dict(e.headers), e.read()

    # probe_state wants (method, url) -> (status, text).
    def call_text(method, url, body=None):
        st, _, raw = call(method, url, body)
        return st, raw.decode('utf-8', 'replace')

    proj = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"
    print(f'SANDBOX. prefix {PREFIX}')
    before = probe_state.snapshot(call_text, proj, WATCHED)

    st, txt = call_text('GET', f'{proj}/requirements?page-size=1&fields=id,type-id')
    first = (json.loads(txt).get('entities') or [{}])[0]
    body = json.dumps({'Fields': [
        {'Name': 'name', 'values': [{'value': PREFIX + '-IMG'}]},
        {'Name': 'parent-id', 'values': [{'value': first_value(first, 'id')}]},
        {'Name': 'type-id', 'values': [{'value': first_value(first, 'type-id') or '1'}]},
    ], 'Type': 'requirement'}).encode()
    st, _, raw = call('POST', f'{proj}/requirements', body, 'application/json')
    if st not in (200, 201):
        print(f'create HTTP {st}: {mask(raw.decode("utf-8", "replace"))[:200]}')
        return 1
    rid = first_value(json.loads(raw), 'id')
    print(f'subject requirement {rid}')

    jpg, png = images()
    cases = [('H1', 'photo.jpg', 'image/jpeg', jpg, '1'), ('H2', 'noise.png', 'image/png', png, '1'),
             ('H3', 'plain.jpg', 'image/jpeg', jpg, '0')]
    for label, name, ctype, data, subtype in cases:
        fname = f'{PREFIX}-{name}'
        boundary = '----AltAlmProbe' + datetime.datetime.now().strftime('%H%M%S%f')
        crlf = '\r\n'
        parts = ''.join(f'--{boundary}{crlf}Content-Disposition: form-data; name="{k}"{crlf}{crlf}{v}{crlf}'
                        for k, v in (('filename', fname), ('description', 'probe 52'), ('ref-subtype', subtype)))
        filehead = (f'--{boundary}{crlf}Content-Disposition: form-data; name="file"; filename="{fname}"{crlf}'
                    f'Content-Type: {ctype}{crlf}{crlf}').encode()
        tail = f'{crlf}--{boundary}--{crlf}'.encode()
        st, _, raw = call('POST', f'{proj}/requirements/{rid}/attachments', parts.encode() + filehead + data + tail,
                          f'multipart/form-data; boundary={boundary}')
        att = first_value(json.loads(raw), 'id') if st in (200, 201) else None
        size = first_value(json.loads(raw), 'file-size') if st in (200, 201) else None
        if not att:
            print(f'{label} upload HTTP {st}: {mask(raw.decode("utf-8", "replace"))[:160]}')
            continue
        st2, h2, got = call('GET', f'{proj}/requirements/{rid}/attachments/{att}?by-id=true',
                            accept='application/octet-stream')
        print(f'{label} {name} ref-subtype={subtype}: upload HTTP {st}, sent {len(data)} B, ALM file-size {size}; '
              f'download HTTP {st2} {len(got)} B; byte-identical {got == data}; '
              f'sha256 sent {hashlib.sha256(data).hexdigest()[:12]} got {hashlib.sha256(got).hexdigest()[:12]}')

    after = probe_state.snapshot(call_text, proj, WATCHED)
    probe_state.print_diff(probe_state.diff(before, after), before, after, mask)
    call('DELETE', base + '/rest/site-session')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
