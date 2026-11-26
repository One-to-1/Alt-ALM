"""Probe 40 - what does an attachment UPLOAD actually do, beyond "201"?

Probes 6 and 35 settled the wire recipe: hand-built multipart, text parts first, `file` part LAST.
That is enough to make one upload succeed. It is not enough to build an upload button on, because
the button will meet cases a single happy-path upload never exercised:

  1. What does the 201 RETURN? An entity with an id lets the BFF report the new row; nothing means
     a follow-up list read, and a 5xx means verify-by-query - by WHAT key, if not an id?
  2. Which name wins - the `filename` form part, or the `filename=` on the file part's
     Content-Disposition? If they can disagree, the BFF must send them equal or pick one.
  3. A DUPLICATE name, without and with `override-existing-attachment=Y`. Silent overwrite would be
     data loss behind a 201; a refusal must be told apart from a 5xx-that-committed.
  4. Names with non-ASCII and punctuation - do they round-trip into the list exactly?
  5. A 0-byte file, and a body over the documented 10000 KB MAX_REQUEST_LENGTH default. The
     interesting answer is the SHAPE of a refusal: clean 4xx, or 5xx that may have committed.
  6. Every module that shows an Attachments tab - not just requirements (a rule verified on a
     subset is a rule about that subset).
  7. Delete: is it DELETE .../attachments/{id}?by-id=true, and is the row then gone?
  8. What does an upload do to the PARENT - ver-stamp and the `attachment` flag?

Refuting observation, per question, is printed next to it. Judged on what the LIST reads back, not
on the upload's status - probe 4 showed a 5xx can commit, and probe 35 showed a 200 can be the
wrong document.

WRITES. Sandbox only. ALTALM-PROBE-<timestamp> names. Records are KEPT (user, 2026-08-20); the
before/after diff attributes the run. Attachments deleted in step 7 are the feature under test, not
cleanup. Output is ASCII-only (non-ASCII names are printed escaped).

    python scripts/probe/probe-attachment-upload.py
"""
import datetime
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
STAMP = datetime.datetime.now().strftime('%Y%m%d-%H%M%S')
PREFIX = 'ALTALM-PROBE-' + STAMP

# Every module whose records carry an Attachments tab in the SPA.
MODULES = ('requirements', 'tests', 'defects', 'test-sets', 'test-instances', 'runs',
           'design-steps', 'releases', 'release-cycles')
WATCHED = ('requirements', 'tests', 'defects', 'test-sets')
MASK = []


def mask(s):
    out = str(s)
    for t in MASK:
        if t:
            out = re.sub(re.escape(t), 'REDACTED', out, flags=re.I)
    return out


def ascii_repr(s):
    return s.encode('ascii', 'backslashreplace').decode('ascii')


def first_value(entity, name):
    for f in entity.get('Fields', []) or []:
        if f.get('Name') == name:
            vals = f.get('values') or []
            return vals[0].get('value') if vals else None
    return None


def multipart(form_name, file_name, payload, ctype='text/plain', extra=()):
    """Hand-built, file part LAST (probe round 3). `form_name` None omits the `filename` part."""
    boundary = '----AltAlmProbe40' + datetime.datetime.now().strftime('%H%M%S%f')
    crlf = '\r\n'
    parts = []
    fields = ([('filename', form_name)] if form_name is not None else []) + list(extra)
    for key, val in fields:
        parts.append(f'--{boundary}{crlf}'
                     f'Content-Disposition: form-data; name="{key}"{crlf}{crlf}{val}{crlf}')
    head = ''.join(parts).encode('utf-8')
    filehead = (f'--{boundary}{crlf}'
                f'Content-Disposition: form-data; name="file"; filename="{file_name}"{crlf}'
                f'Content-Type: {ctype}{crlf}{crlf}').encode('utf-8')
    tail = f'{crlf}--{boundary}--{crlf}'.encode('utf-8')
    return head + filehead + payload + tail, f'multipart/form-data; boundary={boundary}'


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
        h = {'Accept': accept}
        if method != 'GET':
            h['X-XSRF-TOKEN'] = xsrf
        if ctype:
            h['Content-Type'] = ctype
        try:
            with op.open(urllib.request.Request(url, data=body, headers=h, method=method),
                         timeout=180) as r:
                return r.status, dict(r.headers), r.read()
        except urllib.error.HTTPError as e:
            return e.code, dict(e.headers), e.read()

    def call_text(method, url, body=None):
        st, _, raw = call(method, url, body)
        return st, raw.decode('utf-8', 'replace')

    def short(raw, n=260):
        return mask(raw.decode('utf-8', 'replace'))[:n].replace('\n', ' ')

    proj = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"

    def listing(coll, rid):
        st, _, raw = call('GET', f'{proj}/{coll}/{rid}/attachments?page-size=200'
                                 '&fields=id,name,file-size,description,ref-subtype')
        if st != 200:
            return None
        return [{k: first_value(e, k) for k in ('id', 'name', 'file-size', 'description')}
                for e in json.loads(raw).get('entities') or []]

    def parent_state(coll, rid):
        st, _, raw = call('GET', f'{proj}/{coll}/{rid}')
        if st != 200:
            return None
        j = json.loads(raw)
        return {'ver': first_value(j, 'ver-stamp'), 'attachment': first_value(j, 'attachment')}

    def upload(coll, rid, form_name, file_name, payload, extra=()):
        body, ctype = multipart(form_name, file_name, payload, extra=extra)
        return call('POST', f'{proj}/{coll}/{rid}/attachments', body, ctype)

    def describe_upload(st, hdrs, raw):
        ct = hdrs.get('Content-Type')
        loc = hdrs.get('Location')
        line = f'HTTP {st}, Content-Type={ct!r}'
        if loc:
            line += f', Location=...{mask(loc)[-60:]!r}'
        try:
            j = json.loads(raw)
            if isinstance(j, dict) and 'Fields' in j:
                line += f"\n      body: entity id={first_value(j, 'id')!r} " \
                        f"name={ascii_repr(first_value(j, 'name') or '')!r} " \
                        f"size={first_value(j, 'file-size')!r}"
            else:
                line += f'\n      body: {short(raw)}'
        except ValueError:
            line += f'\n      body ({len(raw)} bytes): {short(raw)}'
        return line

    print(f'SANDBOX. prefix {PREFIX}')
    before = probe_state.snapshot(call_text, proj, WATCHED)
    print('   before: ' + ', '.join(f'{k}={len(before[k])}' for k in WATCHED) + '\n')

    try:
        # ---- a fresh requirement to hold the main experiments --------------------------------
        st, txt = call_text('GET', f'{proj}/requirements?page-size=1&fields=id,type-id'
                                   '&query={parent-id[0]}')
        first = (json.loads(txt).get('entities') or [{}])[0]
        body = json.dumps({'Fields': [
            {'Name': 'name', 'values': [{'value': PREFIX + '-UPL'}]},
            {'Name': 'parent-id', 'values': [{'value': first_value(first, 'id')}]},
            {'Name': 'type-id', 'values': [{'value': first_value(first, 'type-id') or '1'}]},
        ], 'Type': 'requirement'}).encode()
        st, _, raw = call('POST', f'{proj}/requirements', body, 'application/json')
        if st not in (200, 201):
            print(f'   create HTTP {st}: {short(raw)}')
            return 1
        rid = first_value(json.loads(raw), 'id')
        print(f'-- subject requirement: {rid}')

        # ---- 1 + 8: plain upload, response shape, parent effect ------------------------------
        print('\n-- 1/8. plain upload: what comes back, and what happens to the parent')
        p0 = parent_state('requirements', rid)
        name1 = PREFIX + '-a.txt'
        payload1 = b'probe 40 version one\n'
        st, hdrs, raw = upload('requirements', rid, name1, name1, payload1)
        print('   ' + describe_upload(st, hdrs, raw))
        p1 = parent_state('requirements', rid)
        print(f'   parent before={p0} after={p1}')
        lst = listing('requirements', rid)
        print(f'   list now: {[(a["id"], ascii_repr(a["name"] or ""), a["file-size"]) for a in lst or []]}')

        # ---- 2: form part vs file-part filename ----------------------------------------------
        print('\n-- 2. `filename` part says X, file part says Y - which name is stored?')
        st, hdrs, raw = upload('requirements', rid, PREFIX + '-FORMPART.txt',
                               PREFIX + '-FILEPART.txt', b'which name\n')
        print('   ' + describe_upload(st, hdrs, raw))
        print('   and with NO `filename` part at all (file part only):')
        st, hdrs, raw = upload('requirements', rid, None, PREFIX + '-ONLYFILEPART.txt',
                               b'file part only\n')
        print('   ' + describe_upload(st, hdrs, raw))
        names = sorted(ascii_repr(a['name'] or '') for a in listing('requirements', rid) or [])
        print(f'   names in list: {names}')

        # ---- 3: duplicates -------------------------------------------------------------------
        print('\n-- 3. duplicate name, NO override flag')
        payload_dup = b'probe 40 version TWO, longer than one\n'
        st, hdrs, raw = upload('requirements', rid, name1, name1, payload_dup)
        print('   ' + describe_upload(st, hdrs, raw))
        same = [a for a in listing('requirements', rid) or [] if a['name'] == name1]
        print(f'   rows named {name1[-6:]!r}: {[(a["id"], a["file-size"]) for a in same]} '
              f'(sizes: v1={len(payload1)}, v2={len(payload_dup)})')

        print('   duplicate name WITH override-existing-attachment=Y')
        st, hdrs, raw = upload('requirements', rid, name1, name1, payload_dup,
                               extra=[('override-existing-attachment', 'Y')])
        print('   ' + describe_upload(st, hdrs, raw))
        same = [a for a in listing('requirements', rid) or [] if a['name'] == name1]
        print(f'   rows named {name1[-6:]!r}: {[(a["id"], a["file-size"]) for a in same]}')
        if same:
            _, _, got = call('GET', f'{proj}/requirements/{rid}/attachments/{same[0]["id"]}'
                                    '?by-id=true', accept='application/octet-stream')
            print(f'   bytes now: {"v2" if got == payload_dup else "v1" if got == payload1 else "OTHER"}')

        # ---- 4: awkward names ----------------------------------------------------------------
        print('\n-- 4. awkward names - do they round-trip exactly?')
        for label, nm in (('non-ASCII', f'{PREFIX}-résumé über 日本.txt'),
                          ('spaces+punct', f"{PREFIX}-a b #1 (x) & y's [z] 50%.txt"),
                          ('semicolon+comma', f'{PREFIX}-a;b,c.txt'),
                          ('no extension', f'{PREFIX}-noext')):
            st, hdrs, raw = upload('requirements', rid, nm, nm, b'name test\n')
            stored = [a['name'] for a in listing('requirements', rid) or [] if a['name'] == nm]
            print(f'   {label:16} HTTP {st}  exact round-trip: {bool(stored)}'
                  + ('' if st in (200, 201) else f'  {short(raw, 160)}'))
            if st in (200, 201) and not stored:
                near = [ascii_repr(a['name'] or '') for a in listing('requirements', rid) or []
                        if STAMP in (a['name'] or '') and 'name test' == 'name test']
                print(f'      stored as one of: {near[-3:]}')

        # ---- 5: empty and oversized ----------------------------------------------------------
        print('\n-- 5a. a 0-byte file')
        n_empty = PREFIX + '-empty.txt'
        st, hdrs, raw = upload('requirements', rid, n_empty, n_empty, b'')
        print('   ' + describe_upload(st, hdrs, raw))
        print(f'   listed: {[a["file-size"] for a in listing("requirements", rid) or [] if a["name"] == n_empty]}')

        print('\n-- 5b. ~10.5 MB, over the documented 10000 KB MAX_REQUEST_LENGTH default')
        n_big = PREFIX + '-big.bin'
        big = hashlib.sha256(b'x').digest() * (10_500_000 // 32)
        st, hdrs, raw = upload('requirements', rid, n_big, n_big, big)
        print('   ' + describe_upload(st, hdrs, raw))
        print(f'   listed afterwards (did it commit?): '
              f'{[a["file-size"] for a in listing("requirements", rid) or [] if a["name"] == n_big]}')

        # ---- 6: every module with an Attachments tab -----------------------------------------
        print('\n-- 6. upload against each module (an existing record, first by id)')
        for coll in MODULES:
            st, txt = call_text('GET', f'{proj}/{coll}?page-size=1&fields=id&order-by={{id[DESC]}}')
            ents = json.loads(txt).get('entities') if st == 200 else None
            if not ents:
                print(f'   {coll:16} no record to test against (HTTP {st})')
                continue
            tid = first_value(ents[0], 'id')
            nm = f'{PREFIX}-{coll}.txt'
            st, hdrs, raw = upload(coll, tid, nm, nm, b'module test\n')
            got = [a for a in listing(coll, tid) or [] if a['name'] == nm]
            print(f'   {coll:16} id={tid:>6}  HTTP {st}  listed: {bool(got)}'
                  + ('' if st in (200, 201) else f'  {short(raw, 160)}'))

        # ---- 7: delete -----------------------------------------------------------------------
        print('\n-- 7. delete by id')
        victim = next((a for a in listing('requirements', rid) or []
                       if a['name'] == PREFIX + '-noext'), None)
        if victim:
            st, hdrs, raw = call('DELETE', f'{proj}/requirements/{rid}/attachments/'
                                           f'{victim["id"]}?by-id=true')
            print(f'   DELETE ...?by-id=true -> HTTP {st}  {short(raw, 160)}')
            still = [a for a in listing('requirements', rid) or [] if a['id'] == victim['id']]
            print(f'   still listed: {bool(still)}')
            p2 = parent_state('requirements', rid)
            print(f'   parent after delete: {p2}')
            st, hdrs, raw = call('DELETE', f'{proj}/requirements/{rid}/attachments/'
                                           f'{victim["id"]}?by-id=true')
            print(f'   DELETE again (already gone) -> HTTP {st}  {short(raw, 160)}')
        else:
            print('   nothing to delete (step 4 did not create the no-extension file)')

    finally:
        print('\n-- what this run changed')
        after = probe_state.snapshot(call_text, proj, WATCHED)
        report = probe_state.diff(before, after)
        probe_state.print_diff(report, before, after, mask)

        call('DELETE', base + '/rest/site-session')
        call('POST', base + '/authentication-point/logout')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
