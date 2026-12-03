"""Probe 64 - Test Resources over REST: readable, and can one be created? (rail "Test Resources", 2026-12-03)

Result: first attempt (parent-id first) 400 "Name is required"; name-first 500 "missing required field
RSC_LOCATION_TYPE" (location-type: read-only in metadata, required on create - probe 9 again); then RSC_CREATED_BY (owner);
with both, see below.

READ, then ONE write: a single ALTALM-PROBE64 resource under the sandbox's resource root. Sandbox only; the record is
kept (cleanup-by-deletion retired 2026-08-20) and attributed by the before/after count. Output masked: counts, ids,
statuses and type names only.

    python scripts/probe/probe-resources.py
"""
import http.cookiejar
import json
import pathlib
import urllib.error
import urllib.parse
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
c = json.loads((ROOT / 'Secrets' / 'ALM_API_credentials.json').read_text(encoding='utf-8'))
base = str(c['alm_adress']).strip().rstrip('/')
base += '' if base.endswith('/qcbin') else '/qcbin'
MASK = [c['domain'], c['project'], urllib.parse.urlparse(base).netloc, c['api_key'], c['api_secret']]


def mask(s):
    s = str(s)
    for t in MASK:
        s = s.replace(t, 'X')
    return s


jar = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
op.open(urllib.request.Request(base + '/rest/oauth2/login', data=json.dumps(
    {'clientId': c['api_key'], 'secret': c['api_secret']}).encode(), headers={'Content-Type': 'application/json'})).read()
xsrf = next((k.value for k in jar if k.name == 'XSRF-TOKEN'), '')
rest = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"


def call(method, path, body=None):
    req = urllib.request.Request(rest + path, method=method, data=None if body is None else json.dumps(body).encode(),
                                 headers={'Accept': 'application/json', 'Content-Type': 'application/json',
                                          'X-XSRF-TOKEN': xsrf})
    try:
        with op.open(req, timeout=60) as r:
            return r.status, json.loads(r.read() or b'{}')
    except urllib.error.HTTPError as e:
        return e.code, mask(e.read()[:300].decode('utf-8', 'replace'))


def fv(e, n):
    for f in e.get('Fields', []):
        if f['Name'] == n:
            v = f.get('values') or []
            return v[0].get('value') if v else None


try:
    st, types = call('GET', '/customization/entities/resource/types')
    tl = (types.get('types') or {}).get('type') if isinstance(types, dict) and isinstance(types.get('types'), dict) \
        else (types.get('types') if isinstance(types, dict) else None)
    print('types', st, json.dumps(tl)[:400] if tl else mask(types)[:300])
    st, before = call('GET', '/resources?page-size=1&fields=id')
    print('resources before', st, before.get('TotalResults'))
    st, roots = call('GET', '/resource-folders?fields=id,parent-id&query=' + urllib.parse.quote('{parent-id[0]}', safe=''))
    root = fv(roots['entities'][0], 'id')
    st, users = call('GET', '/customization/users')
    ulist = users.get('users') or users.get('Users') or {}
    ulist = ulist.get('User') if isinstance(ulist, dict) else ulist
    user = (ulist[0].get('Name') or ulist[0].get('name')) if ulist else ''
    MASK.append(user)
    print('project users', st, len(ulist or []))
    subtype = None
    if tl:
        first = tl[0] if isinstance(tl, list) else tl
        subtype = first.get('id') or first.get('Id')
    # Fields before Type and name first, as every working create in this repo sends them: ALM's JSON writes are
    # order-sensitive (CLAUDE.md), and parent-id first answered 400 "The field 'Name' is required" with name present.
    body = {'Fields': [
        {'Name': 'name', 'values': [{'value': 'ALTALM-PROBE64-resource'}]},
        {'Name': 'parent-id', 'values': [{'value': root}]},
        {'Name': 'subtype-id', 'values': [{'value': subtype}]},
        # Read-only per metadata, yet the create 500s without it ("missing required field RSC_LOCATION_TYPE") - the
        # probe 9 pattern. List 317 "Resource Location": Local / Reference; "Local" = the file is stored in ALM.
        {'Name': 'location-type', 'values': [{'value': 'Local'}]},
        # Then "missing required field RSC_CREATED_BY" = `owner`: a real project user, as the generator picks one
        # (customization/users; the ALM_USER cookie is not a user name - 400 "must not exceed 60"). Never printed.
        {'Name': 'owner', 'values': [{'value': user}]},
        {'Name': 'creation-time', 'values': [{'value': __import__('datetime').date.today().isoformat()}]},
    ], 'Type': 'resource'}
    st, made = call('POST', '/resources', body)
    print('create', st, ('id ' + str(fv(made, 'id'))) if isinstance(made, dict) else made)
    st, after = call('GET', '/resources?page-size=5&fields=id,name,subtype-id,parent-id')
    print('resources after', st, after.get('TotalResults'),
          [(fv(e, 'id'), fv(e, 'subtype-id'), fv(e, 'parent-id')) for e in after.get('entities', [])])
finally:
    for path, m in (('/rest/site-session', 'DELETE'), ('/authentication-point/logout', 'POST')):
        try:
            op.open(urllib.request.Request(base + path, method=m, data=b'' if m == 'POST' else None,
                                           headers={'X-XSRF-TOKEN': xsrf}), timeout=30).read()
        except Exception:
            pass
