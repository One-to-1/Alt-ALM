"""Probe 38 - can Alt-ALM actually WRITE the link rows its relation metadata describes?

P2's linking slice derives a link's create body from `customization/entities/{e}/relations/` rather
than hardcoding one per entity: the relation names the column holding the open record's id, the
column holding the far end's, and the type discriminator when there is one. Against the captured
fixtures that derivation reproduces api-ref 6.2/6.3/6.5's probe-verified bodies exactly, in both
directions. What it has never done is run.

Four questions, in the order they change the code:

  1. Do the DERIVED bodies create? A body that matches the reference document is still only a
     document; api-ref 6.2 and 6.5 were verified with hand-written bodies, not with these.
  2. ⚠️ `defect-links` is ONE table serving SEVEN entity types (probe 23), so a defect's tab strip
     offers nine link tables. api-ref 6.5 says plainly: "Which other `second-endpoint-type` values
     are valid (test? run? test-instance?) is UNVERIFIED beyond `defect` and `requirement`."
     Offering a UI affordance for a create that has never been tried is inventing API behaviour,
     which CLAUDE.md forbids - so this run decides which of them the SPA is allowed to offer.
  3. Does ALM permit a DUPLICATE link - the same two records joined twice? This is not curiosity:
     `LinkService` verifies an UNKNOWN create by asking "which row joins these two records", and
     `singleIdWhere` deliberately answers nothing when several match. If duplicates are possible,
     that is the correct behaviour and the UI should also stop the user creating one; if ALM
     refuses them, the verify is exact and the refusal is ALM's to give.
  4. Deleting a `requirement-coverage` - does its auto-created `test-config-coverage` row go too?
     api-ref 6.2 confirms one is created; nothing confirms it is removed. If it survives, unlinking
     coverage leaves an orphan nothing in this app lists.

Refuting observation for (1): any non-201 on a body built the way `TabService.linkShapeOf` builds
one.

WRITES. Sandbox only. Records are KEPT (user, 2026-08-20) and attributed by the before/after diff;
the one delete here is question 4's experiment, not cleanup. Output is ASCII-only and masked.

    python scripts/probe/probe-link-writes.py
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

# ⚠️ Link collections are deliberately NOT watched by probe_state.snapshot. It reads
# `id,name,ver-stamp`, and a `req-trace` has no `name` - ALM answers an unknown field with a 404
# (probe 17), so the snapshot records the whole collection as unreadable and the diff says "delta
# unknown". The first run of this probe printed `req-traces=1` for exactly that reason: the
# unreadable marker is a one-key dict, and len() of it is 1. Link rows are counted explicitly.
WATCHED = ('requirements', 'tests', 'defects')
LINK_COLLECTIONS = ('req-traces', 'requirement-coverages', 'defect-links')
MASK = []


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

    proj = base + '/rest/domains/' + c['domain'] + '/projects/' + c['project']

    def entity_body(etype, fields):
        # ⚠️ Field ORDER is load-bearing on entity writes (probe 4). `AlmEntityBody` canonicalises
        # it in the BFF; here it is spelled out in the same order the BFF would send.
        return json.dumps({
            'Fields': [{'Name': n, 'values': [{'value': str(v)}]} for n, v in fields],
            'Type': etype,
        }).encode()

    def post(collection, etype, fields, label):
        st, txt = call('POST', proj + '/' + collection, entity_body(etype, fields))
        rid = None
        if st in (200, 201):
            try:
                rid = first_value(json.loads(txt), 'id')
            except (ValueError, KeyError, TypeError):
                rid = None
        detail = ''
        if st not in (200, 201):
            detail = ' | ' + re.sub(r'\s+', ' ', mask(txt))[:170]
        print('   {0:<48} HTTP {1}{2}'.format(label, st, ' id=' + str(rid) if rid else detail))
        return st, rid

    def find(collection, label):
        st, txt = call('GET', proj + '/' + collection + '?fields=id&page-size=1')
        if st != 200:
            print('   ' + collection + ' unreadable (HTTP ' + str(st) + ') - skipping ' + label)
            return None
        rows = json.loads(txt).get('entities') or []
        if not rows:
            print('   no ' + collection + ' in the sandbox - skipping ' + label)
            return None
        return first_value(rows[0], 'id')

    def link_counts(label):
        counts = {}
        for collection in LINK_COLLECTIONS:
            st, txt = call('GET', proj + '/' + collection + '?fields=id&page-size=500')
            counts[collection] = (
                len(json.loads(txt).get('entities') or []) if st == 200 else 'HTTP ' + str(st))
        print('   ' + label + ': ' + ', '.join(k + '=' + str(v) for k, v in counts.items()))
        return counts

    print('SANDBOX. prefix ' + PREFIX)
    before = probe_state.snapshot(call, proj, WATCHED)
    print('   before: ' + ', '.join(k + '=' + str(len(before[k])) for k in WATCHED))
    link_counts('   link rows before')

    try:
        st, txt = call('GET', proj + '/requirements?fields=id,name&page-size=2')
        reqs = [first_value(e, 'id') for e in (json.loads(txt).get('entities') or [])]
        if len(reqs) < 2:
            print('need two requirements; the sandbox has ' + str(len(reqs)))
            return 1
        req_a, req_b = reqs[0], reqs[1]

        print('\n-- 0. targets (created when absent, and kept)')

        test_id = find('tests', 'coverage')
        if test_id is None:
            # ⚠️ Root discovery uses {parent-id[-1]} FIRST, then {parent-id[0]} (probe 15). The
            # reverse order resolves only 2 of 6 trees, and for test-set-folders it silently
            # returns the Recycle Bin - HTTP 200, one row, indistinguishable from correct.
            folder = None
            for sentinel in ('-1', '0'):
                st, txt = call('GET', proj + '/test-folders?query='
                               + probe_state.quote('{parent-id[' + sentinel + ']}')
                               + '&fields=id,name&page-size=5')
                rows = (json.loads(txt).get('entities') or []) if st == 200 else []
                if rows:
                    folder = first_value(rows[0], 'id')
                    break
            if folder:
                # ⚠️ "Test can't be created in the root subject folder" - a 500, and the same shape
                # as the requirement root sentinel (probe 27): the root row exists and accepts
                # folders, but not tests. So a subfolder comes first.
                _, sub = post('test-folders', 'test-folder',
                              [('name', PREFIX + '-folder'), ('parent-id', folder)],
                              'a test subfolder (the root refuses tests)')
                if sub:
                    _, test_id = post('tests', 'test',
                                      [('name', PREFIX + '-test'), ('parent-id', sub),
                                       ('subtype-id', 'MANUAL')],
                                      'create a test to cover')

        defect_id = find('defects', 'defect-links')
        if defect_id is None:
            # `detected-by` is required (a clean 400 naming the DISPLAY label, "Detected By") and is
            # a UsersList, so it has to be a real user - the one this key authenticates as. Added to
            # the mask list before it is used anywhere.
            # ⚠️ The v2 path, not the Core one: `/rest/is-authenticated` is XML-only and
            # answers 406 to an Accept of application/json. The first run of this probe read
            # an empty username from it and then sent an empty `detected-by`, which ALM
            # reported as the field being MISSING - a long way from the cause.
            st, txt = call('GET', base + '/v2/rest/is-authenticated')
            me = ''
            if st == 200:
                try:
                    me = (json.loads(txt).get('AuthenticationInfo') or {}).get('Username') or ''
                except ValueError:
                    me = ''
            if me:
                MASK.append(me)
            # ⚠️ NOT `detection-date` - that name does not exist on this entity (a clean 400,
            # `qccore.unknown-field-name`). The defect's detection date is `creation-time`.
            _, defect_id = post('defects', 'defect',
                                [('name', PREFIX + '-defect'), ('detected-by', me),
                                 ('creation-time', datetime.date.today().isoformat()),
                                 ('severity', '3-High')],
                                'create a defect to link')

        print('\n-- 1. the DERIVED bodies, exactly as TabService builds them')

        cov_id = None
        if test_id:
            # requirement -> coverage: {requirement-id, test-id, entity-type=test}
            _, cov_id = post('requirement-coverages', 'requirement-coverage',
                             [('requirement-id', req_a), ('test-id', test_id),
                              ('entity-type', 'test')],
                             'coverage, from the requirement side')
            if cov_id is None:
                # ⚠️ A failed create is not the same as no row. The first run of this probe got
                # HTTP 500 "Invalid values in removeCoverage input FRec parameter" from this exact
                # body and the row COMMITTED anyway - the 5xx-may-have-committed rule, live, on the
                # write path being built. Every run after that is refused as a duplicate. So the
                # id is looked up rather than taken from the response.
                st, txt = call('GET', proj + '/requirement-coverages?query='
                               + probe_state.quote('{requirement-id[' + str(req_a) + ']'
                                                   + ';test-id[' + str(test_id) + ']}')
                               + '&fields=id&page-size=2')
                rows = (json.loads(txt).get('entities') or []) if st == 200 else []
                if len(rows) == 1:
                    cov_id = first_value(rows[0], 'id')
                    print('   -> the row is there anyway: coverage id=' + str(cov_id))

        # requirement -> req-trace: {from-req-id, to-req-id}
        post('req-traces', 'req-trace',
             [('from-req-id', req_a), ('to-req-id', req_b)],
             'traceability, forward table')

        if defect_id:
            # ⚠️ From a requirement the open record sits at the SECOND endpoint, and the
            # discriminator describes IT. From a defect it sits at the first and the discriminator
            # describes the far end. Both are below; reading the endpoints as fixed positions gets
            # one of the two directions backwards.
            post('defect-links', 'defect-link',
                 [('second-endpoint-id', req_a), ('first-endpoint-id', defect_id),
                  ('second-endpoint-type', 'requirement')],
                 'defect link, written from the requirement side')

        print('\n-- 2. the six UNVERIFIED second-endpoint-type values a defect tab offers')
        print('   (api-ref 6.5 verified only `defect` and `requirement`)')
        if defect_id:
            for target_type, collection in (('test', 'tests'),
                                            ('test-set', 'test-sets'),
                                            ('test-instance', 'test-instances'),
                                            ('run', 'runs'),
                                            ('run-step', 'run-steps'),
                                            ('test-config', 'test-configs')):
                target = find(collection, 'a defect link to a ' + target_type)
                if target is None:
                    continue
                post('defect-links', 'defect-link',
                     [('first-endpoint-id', defect_id), ('second-endpoint-id', target),
                      ('second-endpoint-type', target_type)],
                     'link a defect to a ' + target_type)

        print('\n-- 3. does ALM accept the SAME link twice?')
        post('req-traces', 'req-trace',
             [('from-req-id', req_a), ('to-req-id', req_b)],
             'the identical trace, a second time')
        st, txt = call('GET', proj + '/req-traces?query='
                       + probe_state.quote('{from-req-id[' + str(req_a) + ']'
                                           + ';to-req-id[' + str(req_b) + ']}')
                       + '&fields=id&page-size=5')
        rows = (json.loads(txt).get('entities') or []) if st == 200 else []
        print('   rows joining those two requirements now: ' + str(len(rows)))
        if len(rows) > 1:
            print('   -> DUPLICATES ARE POSSIBLE. singleIdWhere answering nothing on several is')
            print('      right, and the UI should refuse a link that already exists.')
        elif len(rows) == 1:
            print('   -> ALM keeps one row, so the identity verify selects exactly one.')

        print('\n-- 4. does deleting a coverage remove its auto-created test-config-coverage?')
        if cov_id:
            st, txt = call('GET', proj + '/test-config-coverages?query='
                           + probe_state.quote('{first-endpoint-id[' + str(cov_id) + ']}')
                           + '&fields=id&page-size=5')
            side = (json.loads(txt).get('entities') or []) if st == 200 else []
            print('   test-config-coverage rows for coverage ' + str(cov_id) + ': ' + str(len(side)))
            if side:
                side_id = first_value(side[0], 'id')
                st, _ = call('DELETE', proj + '/requirement-coverages/' + str(cov_id))
                print('   DELETE requirement-coverages/' + str(cov_id) + ': HTTP ' + str(st))
                st, txt = call('GET', proj + '/test-config-coverages?query='
                               + probe_state.quote('{id[' + str(side_id) + ']}')
                               + '&fields=id&page-size=1')
                left = (json.loads(txt).get('entities') or []) if st == 200 else []
                if left:
                    print('   *** THE SIDE ROW SURVIVED. Unlinking coverage orphans it.')
                else:
                    print('   -> the side row went with it. Deleting the coverage is enough.')
        else:
            print('   skipped: no coverage row was created')

    finally:
        print('\n-- what this run changed')
        after = probe_state.snapshot(call, proj, WATCHED)
        probe_state.print_diff(probe_state.diff(before, after), before, after, mask)
        link_counts('   link rows after ')

        call('DELETE', base + '/rest/site-session')
        call('POST', base + '/authentication-point/logout')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
