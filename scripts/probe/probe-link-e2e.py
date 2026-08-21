"""Probe 39 - linking end to end through the running BFF, in the SPA's own request shapes.

Probe 38 proved ALM accepts the derived bodies. This proves Alt-ALM builds them: the tab strip is
read the way the detail pane reads it, the link is posted to the route the picker posts to, the tab
is re-read the way it re-reads itself, and the link is removed the way the unlink button removes it.

⚠️ The gap this closes is the one a unit test cannot: `TabServiceTest` pins the derived shape against
fixtures, and `LinkServiceTest` pins the body against a stubbed strip. Neither shows the two halves
agreeing over HTTP against a live project, which is where a key mismatch between "the tab the client
was shown" and "the tab the server looks up" would appear.

Checks, in order:

  1. The strip advertises a link shape for coverage, traceability and defect links, and for nothing
     else on the requirement.
  2. POST .../links/{tab}/{table} creates the row -> 201.
  3. The tab's rows then include it, with the far end resolved.
  4. DELETE on the LINK collection removes it -> 200, and the row is gone.
  5. The refusals are refusals: self-link, a non-numeric target, an unknown tab, and a table that
     takes no links each answer 400 rather than writing something.

Needs the BFF running on :8080 with Secrets/local.properties. WRITES, sandbox only. Records are
KEPT except the link this probe creates, which step 4 removes as the experiment itself. ASCII only.

    python scripts/probe/probe-link-e2e.py
"""
import json
import urllib.error
import urllib.parse
import urllib.request

BFF = 'http://localhost:8080'
COLLECTION = 'requirements'

passed = 0
failed = 0


def check(label, ok, detail=''):
    global passed, failed
    if ok:
        passed += 1
        print('   PASS  ' + label)
    else:
        failed += 1
        print('   FAIL  ' + label + ('  | ' + detail if detail else ''))


def call(method, path, body=None):
    data = json.dumps(body).encode() if body is not None else None
    headers = {'Accept': 'application/json'}
    if data is not None:
        headers['Content-Type'] = 'application/json'
    request = urllib.request.Request(BFF + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(request, timeout=90) as r:
            return r.status, json.loads(r.read().decode('utf-8', 'replace') or 'null')
    except urllib.error.HTTPError as e:
        raw = e.read().decode('utf-8', 'replace')
        try:
            return e.code, json.loads(raw or 'null')
        except ValueError:
            return e.code, {'raw': raw[:200]}
    except urllib.error.URLError as e:
        return 0, {'error': str(e.reason)}


def main():
    status, _ = call('GET', '/actuator/health')
    if status != 200:
        print('The BFF is not answering on ' + BFF + '. Start it first.')
        return 1

    print('-- 1. the strip, read the way the detail pane reads it')
    status, strip = call('GET', '/api/tabs/' + COLLECTION)
    if status != 200:
        print('   could not read the tab strip: HTTP ' + str(status) + ' ' + str(strip)[:200])
        return 1

    linkable = []
    for tab in strip.get('tabs', []):
        for table in tab.get('tables', []):
            if table.get('link'):
                linkable.append((tab, table))

    advertised = sorted({tab['collection'] for tab, _ in linkable})
    print('   linkable tables: ' + str(len(linkable)) + ' across ' + str(advertised))
    check('coverage, traceability and defect links are all linkable',
          advertised == ['defect-links', 'req-traces', 'requirement-coverages'],
          'got ' + str(advertised))
    check('attachments are not linkable',
          all(tab['collection'] != 'attachments' for tab, _ in linkable))

    coverage = next(((tab, t) for tab, t in linkable
                     if tab['collection'] == 'requirement-coverages'), None)
    if coverage is None:
        print('   no coverage table to link into; nothing further to test')
        return 1
    cov_tab, cov_table = coverage
    print('   coverage link shape: ' + json.dumps(cov_table['link'], sort_keys=True))

    # ---- the two ends ---------------------------------------------------------------------
    status, grid = call('GET', '/api/grid/' + COLLECTION + '?pageSize=1&start=1')
    req_id = grid['rows'][0]['id']
    status, tests = call('GET', '/api/grid/' + cov_table['targetCollection'] + '?pageSize=1&start=1')
    if status != 200 or not tests.get('rows'):
        print('   no ' + cov_table['targetCollection'] + ' to link to; run probe 38 first')
        return 1
    test_id = tests['rows'][0]['id']
    print('   linking requirement ' + req_id + ' to ' + cov_table['targetEntity'] + ' ' + test_id)

    link_path = ('/api/records/' + COLLECTION + '/' + req_id
                 + '/links/' + urllib.parse.quote(cov_tab['key'])
                 + '/' + urllib.parse.quote(cov_table['key']))

    print('\n-- 2. creating the link, at the route the picker posts to')
    status, created = call('POST', link_path, {'targetId': test_id})
    check('HTTP 201', status == 201, 'HTTP ' + str(status) + ' ' + str(created)[:160])
    # ⚠️ NOT 'COMMITTED'. On this project ALM answers every coverage create with a 5xx and commits
    # anyway (probe 38), so the honest outcome is UNKNOWN with verification resolving it. Asserting
    # COMMITTED here would be asserting that ALM behaves the way the documentation implies.
    check('the outcome is resolved, one way or the other',
          created.get('outcome') == 'COMMITTED'
          or (created.get('outcome') == 'UNKNOWN' and created.get('verified')),
          str(created)[:160])
    link_row_id = created.get('id')

    print('\n-- 3. the tab now lists it, with the far end resolved')
    status, rows = call('GET', '/api/tabs/' + COLLECTION + '/' + req_id
                        + '/' + urllib.parse.quote(cov_tab['key']))
    table_rows = next((t for t in (rows or []) if t['tableKey'] == cov_table['key']), None)
    ids = [r['id'] for r in table_rows['grid']['rows']] if table_rows else []
    check('the new link row is in the tab', link_row_id in ids,
          'row ' + str(link_row_id) + ' not among ' + str(ids))
    targets = (table_rows or {}).get('targets', {})
    check('its far end resolves to the record that was linked',
          targets.get(str(link_row_id), {}).get('id') == test_id,
          str(targets.get(str(link_row_id))))

    print('\n-- 5. the refusals (run before the delete, so a failure leaves the row findable)')
    status, body = call('POST', link_path, {'targetId': req_id})
    check('a self-link is 400', status == 400, 'HTTP ' + str(status))
    status, body = call('POST', link_path, {'targetId': '21;drop'})
    check('a non-numeric target is 400', status == 400, 'HTTP ' + str(status))
    status, body = call('POST', '/api/records/' + COLLECTION + '/' + req_id + '/links/nope/tbl',
                        {'targetId': test_id})
    check('an unknown tab is 400', status == 400, 'HTTP ' + str(status))

    attachment = next((t for t in strip.get('tabs', []) if t.get('attachment')), None)
    if attachment and attachment.get('tables'):
        status, body = call('POST', '/api/records/' + COLLECTION + '/' + req_id
                            + '/links/' + urllib.parse.quote(attachment['key'])
                            + '/' + urllib.parse.quote(attachment['tables'][0]['key']),
                            {'targetId': test_id})
        check('a table that takes no links is 400', status == 400, 'HTTP ' + str(status))
        check('...and says so rather than 404-ing',
              'does not take new links' in json.dumps(body), str(body)[:160])

    print('\n-- 4. unlinking, at the route the unlink button uses')
    if link_row_id:
        # ⚠️ The LINK collection and the LINK row's id. `.../tests/21` here would delete the test.
        status, removed = call('DELETE', '/api/records/' + cov_table['link']['collection']
                               + '/' + str(link_row_id))
        check('HTTP 200', status == 200, 'HTTP ' + str(status) + ' ' + str(removed)[:160])
        check('the outcome is resolved, one way or the other',
              removed.get('outcome') == 'COMMITTED'
              or (removed.get('outcome') == 'UNKNOWN' and removed.get('verified')),
              str(removed)[:160])

        status, rows = call('GET', '/api/tabs/' + COLLECTION + '/' + req_id
                            + '/' + urllib.parse.quote(cov_tab['key']))
        table_rows = next((t for t in (rows or []) if t['tableKey'] == cov_table['key']), None)
        ids = [r['id'] for r in table_rows['grid']['rows']] if table_rows else []
        check('the row is gone from the tab', link_row_id not in ids, str(ids))

        status, still = call('GET', '/api/grid/' + cov_table['targetCollection']
                             + '?pageSize=200&start=1')
        check('the LINKED RECORD survives the unlink',
              any(r['id'] == test_id for r in still.get('rows', [])),
              'test ' + str(test_id) + ' is gone - the unlink deleted the wrong row')

    print('\n' + str(passed) + ' passed, ' + str(failed) + ' failed')
    return 0 if failed == 0 else 1


if __name__ == '__main__':
    raise SystemExit(main())
