"""Probe 57 - can a favorite be written over REST, and in what shape? (P6 #117/#160, 2026-12-03)

User-approved (2026-12-02, "yes to all": writing ALM favorites). SANDBOX ONLY, ALTALM-* names, kept (no deletion;
attributed by a before/after snapshot diff, probe_state.py). Output masked, ASCII: statuses, counts, field NAMES
and value SHAPES - never values of other people's favorites.

  python scripts/probe/probe-favorites-write.py read    # metadata + existing shapes, no writes
  python scripts/probe/probe-favorites-write.py write   # one create, one rename, read back, diff

  H1  POST favorites with name + parent folder + filter + layout creates a favorite (201)
  H2  it reads back through the same GET the grid's picker uses, with the filter/sort/columns we sent
  H3  PUT favorites/{id} with a new name renames it in place
"""
import http.cookiejar
import json
import pathlib
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import probe_state  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parents[2]
SECRETS = ROOT / 'Secrets' / 'ALM_API_credentials.json'
MASK = []


def mask(s):
    out = str(s)
    for t in MASK:
        if t:
            out = re.sub(re.escape(t), 'REDACTED', out, flags=re.I)
    return out.encode('ascii', 'backslashreplace').decode('ascii')


def shape(v):
    """A value's shape: letters -> a, digits -> 9, structure kept. Never the value itself."""
    return re.sub(r'[0-9]+', '9', re.sub(r'[A-Za-z]+', 'a', str(v)))[:160]


def main(phase):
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

    def call(method, url, body=None):
        if not url.startswith('http'):
            url = rest + url
        data = None if body is None else json.dumps(body).encode()
        h = {'Accept': 'application/json', 'X-XSRF-TOKEN': xsrf}
        if data is not None:
            h['Content-Type'] = 'application/json'
        try:
            with op.open(urllib.request.Request(url, data=data, method=method, headers=h), timeout=60) as r:
                return r.status, r.read().decode('utf-8', 'replace')
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode('utf-8', 'replace')

    def err(text):
        try:
            j = json.loads(text)
            # A required-field refusal names an ALM field LABEL (metadata, not record data): print it as is.
            # A general error is a server exception naming server classes - also not record data.
            t = j.get('Title') if j.get('Id') in ('qccore.required-field-missing', 'qccore.general-error')                 else shape(j.get('Title'))
            return f"{j.get('Id')}: {t}"
        except Exception:
            return shape(text[:120])

    try:
        for ent in ('favorite', 'favorite-folder'):
            st, text = call('GET', f'/customization/entities/{ent}/fields')
            print(f'--- metadata {ent}: HTTP {st}')
            if st == 200:
                j = json.loads(text)
                fl = j.get('Fields', j.get('fields', []))
                fl = fl.get('Field', []) if isinstance(fl, dict) else fl
                for f in fl:
                    g = {k.lower(): v for k, v in f.items()}
                    print(f"   {str(g.get('name')):24} {str(g.get('type')):11} req={g.get('required')} "
                          f"edit={g.get('editable')} size={g.get('size')} sys={g.get('system')}")
        for coll in ('favorite-folders', 'favorites'):
            st, text = call('GET', f'/{coll}?page-size=2000')
            rows = json.loads(text).get('entities', []) if st == 200 else []
            print(f'--- {coll}: HTTP {st}, {len(rows)} rows')
            for e in rows[:6]:
                fields = {f['Name']: [v.get('value') for v in (f.get('values') or [])] for f in e.get('Fields', [])}
                own = str((fields.get('name') or [''])[0] or '').startswith('ALTALM')
                print('   ' + ', '.join(f"{k}={(v[0] if own else shape(v[0])) if v else '-'}"
                                        for k, v in sorted(fields.items())))
        if phase != 'write':
            return

        # favorite-folders through probe_state; favorites answer their own {"Favorites":[..]} envelope, which
        # probe_state cannot see (it reads `entities`), so they get a direct id/name snapshot of their own.
        colls = ['favorite-folders']

        def fav_ids():
            st, text = call('GET', '/favorites?page-size=2000')
            return {str(f.get('id')): f.get('name') for f in json.loads(text).get('Favorites', [])} if st == 200 else None
        before = probe_state.snapshot(lambda m, u: call(m, u), '', colls)
        fav_before = fav_ids()
        # Module 3 = requirements (read off an enrolled project's requirement favorites; module 0 = defects). The
        # sandbox's desktop "Public" folder for module 3 is the parent; is-public/module-id come from it.
        st, text = call('GET', '/favorite-folders?page-size=2000&fields=id,name,module-id,is-public,web-client')
        folders = json.loads(text).get('entities', [])

        def fv(e, n):
            return next(((f.get('values') or [{}])[0].get('value') for f in e['Fields'] if f['Name'] == n), None)
        parent = next(fv(e, 'id') for e in folders
                      if fv(e, 'module-id') == '3' and fv(e, 'is-public') == 'Y' and fv(e, 'web-client') == 'N'
                      and fv(e, 'name') == 'Public')
        print(f'--- parent: the module-3 public folder, id {parent}')
        name = 'ALTALM-PROBE57-fav'
        cols = ''.join(f'<Column><Entity>requirement</Entity><Name>{n}</Name><Width>{w}</Width></Column>'
                       for n, w in (('id', 60), ('name', 220)))
        xml = (f'<Favorite><module-id>3</module-id><parent-id>{parent}</parent-id><name>{name}</name>'
               '<is-public>Y</is-public>'
               '<Filter KeepHierarchical="false" KeepDescendants="false" Entity="requirement">'
               '<Where><Field Value="ALTALM*" Name="name"/></Where><Grouping/>'
               '<Sort><Field Name="id" Direction="Descending" Order="1"/></Sort></Filter>'
               f'<Layout><ViewLogicalName>GRID</ViewLogicalName><VisibleColumns>{cols}</VisibleColumns></Layout>'
               '</Favorite>')

        def raw(method, url, data, ctype):
            h = {'Accept': 'application/json', 'X-XSRF-TOKEN': xsrf, 'Content-Type': ctype}
            try:
                with op.open(urllib.request.Request(rest + url, data=data.encode(), method=method, headers=h),
                             timeout=60) as r:
                    return r.status, r.read().decode('utf-8', 'replace')
            except urllib.error.HTTPError as e:
                return e.code, e.read().decode('utf-8', 'replace')

        st, text = raw('POST', '/favorites', xml, 'application/xml')
        print(f'--- H1a POST favorites, XML <Favorite>: HTTP {st} {"" if st < 300 else err(text)}')
        committed = any(str(n or '').startswith('ALTALM') for n in (fav_ids() or {}).values())
        if st >= 400 and not committed:
            js = {"module-id": 3, "parent-id": int(parent), "name": name, "is-public": True,
                  "Filter": {"Where": {"Field": [{"Name": "name", "Value": "ALTALM*"}]},
                             "Sort": {"Field": [{"Name": "id", "Direction": "Descending", "Order": 1}]},
                             "Grouping": {"Field": []}, "KeepHierarchical": False, "KeepDescendants": False,
                             "Entity": "requirement"},
                  "Layout": {"ViewLogicalName": "GRID",
                             "columns": [{"Name": "id", "Width": 60, "Entity": "requirement"},
                                         {"Name": "name", "Width": 220, "Entity": "requirement"}]}}
            st, text = raw('POST', '/favorites', json.dumps(js), 'application/json')
            print(f'--- H1b POST favorites, JSON mirror: HTTP {st} {"" if st < 300 else err(text)}')
        if st < 300:
            print(f'   response keys: {sorted(json.loads(text).keys()) if text.strip().startswith("{") else shape(text[:80])}')
        # Find ours by name either way - a 5xx may have committed (it is attributed by the diff below).
        st, text = call('GET', '/favorites?page-size=2000')
        mine = [f for f in json.loads(text).get('Favorites', []) if str(f.get('name', '')).startswith('ALTALM')]
        print(f'--- H2 the picker read: HTTP {st}, {len(mine)} ALTALM favorite(s)')
        for f in mine:
            print(f"   id={f.get('id')} name={f.get('name')} module={f.get('module-id')} public={f.get('is-public')} "
                  f"web={f.get('web-client')} parent={f.get('parent-id')}")
            print(f"   Filter={json.dumps(f.get('Filter'))}")
            print(f"   Layout={json.dumps(f.get('Layout'))}")
        if mine:
            fid = mine[0]['id']
            st, text = raw('PUT', f'/favorites/{fid}', f'<Favorite><name>{name}-renamed</name></Favorite>',
                           'application/xml')
            print(f'--- H3 PUT name only (XML): HTTP {st} {"" if st < 300 else err(text)}')
            st, text = call('GET', '/favorites?page-size=2000')
            again = [f for f in json.loads(text).get('Favorites', []) if str(f.get('id')) == str(fid)]
            for f in again:
                print(f"   after: name={f.get('name')} Filter kept={f.get('Filter') == mine[0].get('Filter')} "
                      f"Layout kept={f.get('Layout') == mine[0].get('Layout')}")
        after = probe_state.snapshot(lambda m, u: call(m, u), '', colls)
        fav_after = fav_ids()
        report = probe_state.diff(before, after)
        print('--- snapshot diff')
        probe_state.print_diff(report, before, after, mask)
        print('surprises:', probe_state.expect(report, {}) or 'none')
        added = sorted(set(fav_after) - set(fav_before))
        removed = sorted(set(fav_before) - set(fav_after))
        print(f'   favorites: {len(fav_before)} -> {len(fav_after)}; added {[(i, fav_after[i]) for i in added]}; '
              f'removed {removed}')
    finally:
        for m, u in (('DELETE', base + '/rest/site-session'), ('POST', base + '/authentication-point/logout')):
            try:
                op.open(urllib.request.Request(u, method=m, headers={'X-XSRF-TOKEN': xsrf}), timeout=30).read()
            except Exception:
                pass


if __name__ == '__main__':
    try:
        main(sys.argv[1] if len(sys.argv) > 1 else 'read')
    except Exception as e:  # never print a raw exception unmasked
        print('probe failed:', mask(repr(e)))
