"""Probe 43 - the record generator's release branch, requirement tree and req-traces (P4a S6).

Asked by the P4a build plan before any S6 code depends on the answers:

  0. Field metadata for release-folder / release / release-cycle / milestone: which fields are
     required, and what are the milestone's date fields actually called? (Names, flags and types
     only - no values.)
  1. POST release-folder -> release -> release-cycle and milestone, every body in exactly the order
     AlmEntityBody emits (name, *-id, everything else, type discriminators last).
  2. A milestone OUTSIDE its release's window: refused? And does a 5xx refusal commit anything?
  3. A cycle (and a milestone) EXACTLY on the release's bounds: accepted, or must it be strictly
     inside?
  4. A child requirement under a parent of EACH requirement type (has-direct-coverage Y and N):
     which types can hold children?
  5. req-traces: A->B, then B->A (the reverse pair), then A->A (a self-trace), then A->B again:
     which are refused, how, and does any refusal commit a row?

Judged on re-reads, not on statuses - probe 4 showed a 5xx can commit.

WRITES. Sandbox only. ALTALM-PROBE-<timestamp> names. Records are KEPT (user, 2026-08-20); the
before/after diff attributes the run. Output is ASCII-only and masked.

    python scripts/probe/probe-gen-release-branch.py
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
STAMP = datetime.datetime.now().strftime('%Y%m%d-%H%M%S')
PREFIX = 'ALTALM-PROBE-' + STAMP
WATCHED = ('release-folders', 'releases', 'release-cycles', 'milestones', 'requirements')
MASK = []

# AlmEntityBody's rank: name 0, *-id 1, other 2, type discriminators 3 (stable within a rank).
_TYPE_DISCRIMINATORS = ('type-id', 'subtype-id', 'type')


def _rank(field):
    if field == 'name':
        return 0
    if field in _TYPE_DISCRIMINATORS:
        return 3
    return 1 if field.endswith('-id') else 2


def mask(s):
    out = str(s)
    for t in MASK:
        if t:
            out = re.sub(re.escape(t), 'REDACTED', out, flags=re.I)
    return out


def ascii_repr(s):
    return str(s).encode('ascii', 'backslashreplace').decode('ascii')


def first_value(entity, name):
    for f in entity.get('Fields', []) or []:
        if f.get('Name') == name:
            vals = f.get('values') or []
            return vals[0].get('value') if vals else None
    return None


def body(entity_type, fields):
    """The write body, in AlmEntityBody's order - the order is part of what is being probed."""
    ordered = sorted(fields, key=lambda kv: _rank(kv[0]))  # sorted() is stable
    return json.dumps({'Fields': [{'Name': k, 'values': [{'value': v}]} for k, v in ordered],
                       'Type': entity_type}).encode()


def d(x):
    return x.strftime('%Y-%m-%d')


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

    def short(raw, n=200):
        txt = raw.decode('utf-8', 'replace') if isinstance(raw, bytes) else str(raw)
        try:  # a QCRestException: Id + Title are the useful part
            j = json.loads(txt)
            if 'Id' in j or 'Title' in j:
                txt = f"{j.get('Id')}: {j.get('Title')}"
        except ValueError:
            pass
        return ascii_repr(mask(txt))[:n].replace('\n', ' ')

    proj = f"{base}/rest/domains/{c['domain']}/projects/{c['project']}"
    q = probe_state.quote

    def create(collection, entity, fields):
        st, raw = call('POST', f'{proj}/{collection}', body(entity, fields))
        rid = None
        if st in (200, 201):
            try:
                rid = first_value(json.loads(raw), 'id')
            except ValueError:
                pass
        return st, rid, raw

    def count(collection, query):
        st, txt = call_text('GET', f'{proj}/{collection}?page-size=50&query=' + q(query))
        if st != 200:
            return f'HTTP {st}'
        return len(json.loads(txt).get('entities') or [])

    def by_name(collection, name):
        return count(collection, '{name["' + name + '"]}')

    def report(label, st, rid, raw, collection=None, name=None):
        tail = '' if st in (200, 201) else '  ' + short(raw)
        line = f'   {label:44} HTTP {st} id={rid}{tail}'
        if collection and st not in (200, 201):
            line += f'\n   {"":44} rows committed by that name: {by_name(collection, name)}'
        print(line)

    print(f'SANDBOX. prefix {PREFIX}')
    before = probe_state.snapshot(call_text, proj, WATCHED)
    print('   before: ' + ', '.join(f'{k}={len(before[k])}' for k in WATCHED) + '\n')
    trace_ids = []

    try:
        # ---- 0: metadata --------------------------------------------------------------------
        print('-- 0. field metadata (required / editable / type) - names only')
        for entity in ('release-folder', 'release', 'release-cycle', 'milestone'):
            st, txt = call_text('GET', f'{proj}/customization/entities/{entity}/fields')
            if st != 200:
                print(f'   {entity}: HTTP {st}')
                continue
            j = json.loads(txt)
            fields = j.get('Fields', {}).get('Field', []) if isinstance(j.get('Fields'), dict) \
                else (j.get('Fields') or [])
            req = [f.get('name') for f in fields if f.get('required')]
            dates = [f'{f.get("name")}:{f.get("type")}' for f in fields
                     if f.get('type') in ('Date', 'DateTime')]
            print(f'   {entity:15} {len(fields)} fields; required={req}')
            print(f'   {"":15} date fields={dates}')

        # ---- 1: the branch, in AlmEntityBody order ------------------------------------------
        print('\n-- 1. release-folder -> release -> release-cycle + milestone (AlmEntityBody order)')
        st, txt = call_text('GET', f'{proj}/release-folders?page-size=5&fields=id,name&query='
                                   + q('{parent-id[-1]}'))
        roots = json.loads(txt).get('entities') if st == 200 else []
        root = first_value(roots[0], 'id') if roots else '1'
        print(f'   release-folder root by parent-id[-1]: {root} ({len(roots or [])} row(s))')
        st, rfld, raw = create('release-folders', 'release-folder',
                               [('name', PREFIX + '-RFLD'), ('parent-id', root)])
        report('release-folder', st, rfld, raw, 'release-folders', PREFIX + '-RFLD')
        if not rfld:
            print('   cannot continue the branch without a folder')
            return 1

        rs, re_ = datetime.date(2027, 1, 1), datetime.date(2027, 3, 31)
        print(f'   field order sent for a release: '
              f'{[k for k, _ in sorted([("name", 0), ("parent-id", 0), ("start-date", 0), ("end-date", 0)], key=lambda kv: _rank(kv[0]))]}')
        st, rel, raw = create('releases', 'release',
                              [('name', PREFIX + '-REL'), ('parent-id', rfld),
                               ('start-date', d(rs)), ('end-date', d(re_))])
        report('release 2027-01-01..2027-03-31', st, rel, raw, 'releases', PREFIX + '-REL')
        if not rel:
            print('   cannot continue without a release')
            return 1

        st, cyc, raw = create('release-cycles', 'release-cycle',
                              [('name', PREFIX + '-CYC-in'), ('parent-id', rel),
                               ('start-date', '2027-01-10'), ('end-date', '2027-02-10')])
        report('cycle strictly inside', st, cyc, raw, 'release-cycles', PREFIX + '-CYC-in')
        st, ms, raw = create('milestones', 'milestone',
                             [('name', PREFIX + '-MS-in'), ('parent-id', rel),
                              ('start-date', '2027-02-01'), ('end-date', '2027-02-15')])
        report('milestone strictly inside (start/end-date)', st, ms, raw, 'milestones', PREFIX + '-MS-in')
        if ms:
            st2, txt = call_text('GET', f'{proj}/milestones/{ms}')
            if st2 == 200:
                j = json.loads(txt)
                print(f'   {"":44} reads back start={first_value(j, "start-date")!r} '
                      f'end={first_value(j, "end-date")!r} parent={first_value(j, "parent-id")!r}')

        # ---- 2: a milestone outside the window ----------------------------------------------
        print('\n-- 2. outside the release window')
        for label, s, e in (('milestone ends after release', '2027-03-01', '2027-04-15'),
                            ('milestone wholly after release', '2027-05-01', '2027-05-10'),
                            ('milestone starts before release', '2026-12-20', '2027-01-15')):
            nm = PREFIX + '-MS-out-' + s
            st, rid, raw = create('milestones', 'milestone',
                                  [('name', nm), ('parent-id', rel), ('start-date', s), ('end-date', e)])
            report(label, st, rid, raw, 'milestones', nm)
        nm = PREFIX + '-CYC-out'
        st, rid, raw = create('release-cycles', 'release-cycle',
                              [('name', nm), ('parent-id', rel),
                               ('start-date', '2027-03-01'), ('end-date', '2027-04-15')])
        report('cycle ends after release (cf. probe 5)', st, rid, raw, 'release-cycles', nm)

        # ---- 3: exactly on the bounds -------------------------------------------------------
        print('\n-- 3. exactly on the release bounds')
        nm = PREFIX + '-CYC-bounds'
        st, rid, raw = create('release-cycles', 'release-cycle',
                              [('name', nm), ('parent-id', rel),
                               ('start-date', d(rs)), ('end-date', d(re_))])
        report('cycle == release window', st, rid, raw, 'release-cycles', nm)
        nm = PREFIX + '-MS-bounds'
        st, rid, raw = create('milestones', 'milestone',
                              [('name', nm), ('parent-id', rel),
                               ('start-date', d(rs)), ('end-date', d(re_))])
        report('milestone == release window', st, rid, raw, 'milestones', nm)
        nm = PREFIX + '-CYC-1day'
        st, rid, raw = create('release-cycles', 'release-cycle',
                              [('name', nm), ('parent-id', rel),
                               ('start-date', '2027-02-20'), ('end-date', '2027-02-20')])
        report('cycle start == end (1 day)', st, rid, raw, 'release-cycles', nm)

        # ---- 4: children under every requirement type --------------------------------------
        print('\n-- 4. a child requirement under a parent of each requirement type')
        st, txt = call_text('GET', f'{proj}/customization/entities/requirement/types')
        types = json.loads(txt).get('types') if st == 200 else []
        if isinstance(types, dict):
            types = types.get('type') or []
        print(f'   {len(types)} requirement types')
        leaf_type = next((t['id'] for t in types if t.get('has-direct-coverage') == 'Y'), None)
        print(f'   child type used throughout: id={leaf_type} (first has-direct-coverage=Y)')
        made = {}
        for t in types:
            tid_, tname, cov = t.get('id'), ascii_repr(t.get('name')), t.get('has-direct-coverage')
            pname = f'{PREFIX}-RQ-{tid_}'
            st, parent, raw = create('requirements', 'requirement',
                                     [('name', pname), ('parent-id', '0'), ('type-id', tid_)])
            if not parent:
                print(f'   type {tid_:>3} {tname:24} cov={cov}  parent create HTTP {st}: {short(raw, 120)}')
                continue
            made[tid_] = parent
            cname = pname + '-child'
            st, child, raw = create('requirements', 'requirement',
                                    [('name', cname), ('parent-id', parent), ('type-id', leaf_type)])
            outcome = f'child HTTP {st}' + ('' if child else f' ({short(raw, 110)}); '
                                            f'committed={by_name("requirements", cname)}')
            # And a child of the SAME type - does a container type nest under itself?
            sname = pname + '-same'
            st2, same, raw2 = create('requirements', 'requirement',
                                     [('name', sname), ('parent-id', parent), ('type-id', tid_)])
            outcome += f'; same-type child HTTP {st2}' + ('' if same else f' ({short(raw2, 90)})')
            print(f'   type {tid_:>3} {tname:24} cov={cov}  {outcome}')

        # ---- 5: req-traces ------------------------------------------------------------------
        print('\n-- 5. req-traces: A->B, B->A, A->A, A->B again')
        leaves = [made[k] for k in made][:2]
        if len(leaves) < 2:
            print('   fewer than two requirements were created; skipping')
        else:
            a, b = leaves

            def trace(frm, to):
                st, rid, raw = create('req-traces', 'req-trace', [('from-req-id', frm), ('to-req-id', to)])
                if rid:
                    trace_ids.append(rid)
                return st, rid, raw

            def traces_between():
                # Per id, never an OR-list: an FK OR-list was a 500 on coverage (S4).
                return tuple(count('req-traces', '{from-req-id[' + x + ']}') for x in (a, b))

            for label, frm, to in (('A->B', a, b), ('B->A (reverse pair)', b, a),
                                   ('A->A (self)', a, a), ('A->B again (duplicate)', a, b)):
                st, rid, raw = trace(frm, to)
                print(f'   {label:24} HTTP {st} id={rid}'
                      + ('' if rid else f'  {short(raw, 140)}')
                      + f'   rows from A,B now: {traces_between()}')
            rows = []
            for frm in (a, b):
                st, txt = call_text('GET', f'{proj}/req-traces?page-size=20&query='
                                           + q('{from-req-id[' + frm + ']}'))
                for e in (json.loads(txt).get('entities') or []) if st == 200 else []:
                    rows.append(('A' if first_value(e, 'from-req-id') == a else 'B',
                                 'A' if first_value(e, 'to-req-id') == a else 'B'))
            print(f'   stored edges (from,to): {rows}')

    finally:
        print('\n-- what this run changed (req-traces counted above; that collection has no name)')
        after = probe_state.snapshot(call_text, proj, WATCHED)
        rep = probe_state.diff(before, after)
        probe_state.print_diff(rep, before, after, mask)
        print(f'   req-trace ids created: {trace_ids}')
        call('DELETE', base + '/rest/site-session')
        call('POST', base + '/authentication-point/logout')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
