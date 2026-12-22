"""Probe 74 - which projects can the API key reach, and in what JSON shape does ALM list them?

    python -I scripts/probe/probe-project-directory.py <repo root>

GETs only, site level: no project is read, nothing is written. Prints JSON *shapes* (keys and types)
and counts - never a domain or project name, which are other teams' data. Compares the live list to
the enrolment in Secrets/local.properties by count only.
"""
import http.cookiejar
import json
import pathlib
import sys
import urllib.error
import urllib.request

ROOT = pathlib.Path(sys.argv[1])
c = json.loads((ROOT / 'Secrets' / 'ALM_API_credentials.json').read_text(encoding='utf-8'))
alm = str(c['alm_adress']).strip().rstrip('/')
if not alm.endswith('/qcbin'):
    alm += '/qcbin'
jar = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
op.open(urllib.request.Request(alm + '/rest/oauth2/login',
                               data=json.dumps({'clientId': c['api_key'], 'secret': c['api_secret']}).encode(),
                               headers={'Content-Type': 'application/json'})).read()
xsrf = next((k.value for k in jar if k.name == 'XSRF-TOKEN'), '')


def get(path):
    try:
        with op.open(urllib.request.Request(alm + path, headers={'Accept': 'application/json'}), timeout=60) as r:
            return r.status, r.read().decode('utf-8', 'replace')
    except urllib.error.HTTPError as e:
        return e.code, ''


def shape(v, depth=0):
    """Keys and types, names replaced by their type - no values."""
    if depth > 5:
        return '...'
    if isinstance(v, dict):
        return {k: shape(x, depth + 1) for k, x in v.items()}
    if isinstance(v, list):
        return [shape(v[0], depth + 1), f'len={len(v)}'] if v else []
    return type(v).__name__


def enrolled():
    p = ROOT / 'Secrets' / 'local.properties'
    out = set()
    for line in p.read_text(encoding='utf-8').splitlines():
        if line.strip().startswith('alt-alm.alm.readable-projects'):
            out |= {x.strip() for x in line.split('=', 1)[1].split(',') if x.strip()}
    return out


try:
    st, txt = get('/rest/domains')
    print('GET domains -> HTTP', st)
    doms = json.loads(txt) if st == 200 else {}
    print('  shape:', json.dumps(shape(doms)))

    st2, txt2 = get('/rest/domains?include-projects-info=y')
    print('GET domains?include-projects-info=y -> HTTP', st2)
    if st2 == 200:
        print('  shape:', json.dumps(shape(json.loads(txt2))))

    names = []
    d = doms.get('Domains', doms.get('domains', {})) if isinstance(doms, dict) else {}
    dl = d.get('Domain', d.get('domain', [])) if isinstance(d, dict) else []
    dl = dl if isinstance(dl, list) else [dl]
    reachable = set()
    for dom in dl:
        dn = dom.get('Name')
        st3, txt3 = get(f'/rest/domains/{urllib.request.quote(dn)}/projects')
        pj = json.loads(txt3) if st3 == 200 else {}
        if not names:
            print('GET domains/{d}/projects -> HTTP', st3, ' shape:', json.dumps(shape(pj)))
        names.append(dn)
        p = pj.get('Projects', pj.get('projects', {})) if isinstance(pj, dict) else {}
        pl = p.get('Project', p.get('project', [])) if isinstance(p, dict) else []
        pl = pl if isinstance(pl, list) else [pl]
        for proj in pl:
            reachable.add(f"{dn}/{proj.get('Name')}")
    en = enrolled()
    sandbox = f"{c['domain']}/{c['project']}"
    print('domains:', len(names), ' reachable projects:', len(reachable))
    print('enrolled (local.properties):', len(en), ' sandbox reachable:', sandbox in reachable)
    print('reachable but not enrolled:', len(reachable - en - {sandbox}))
    print('enrolled but not reachable:', len(en - reachable))
finally:
    for m, u in (('DELETE', '/rest/site-session'), ('POST', '/authentication-point/logout')):
        try:
            op.open(urllib.request.Request(alm + u, method=m, headers={'X-XSRF-TOKEN': xsrf}), timeout=30).read()
        except Exception:
            pass
