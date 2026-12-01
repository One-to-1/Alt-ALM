"""Live check of the parameter edit route, through the local BFF, against the SANDBOX only.

No project query param is sent, so every call resolves to the sandbox. Records are kept (probe policy);
every name carries the ALTALM- prefix.
"""
import json
import time
import urllib.error
import urllib.parse
import urllib.request

BFF = "http://localhost:8080"


def call(method, path, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BFF + path, data=data, method=method,
                                 headers={"Content-Type": "application/json", "Origin": BFF})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, raw.decode(errors="replace")[:300]


def params_of(test_id):
    q = urllib.parse.urlencode([("pageSize", "100"), ("start", "1"), ("filter", f"parent-id:{test_id}")])
    s, g = call("GET", f"/api/grid/test-parameters?{q}")
    assert s == 200, (s, g)
    return {r["id"]: r["values"] for r in g["rows"]}


def show(label, status, body):
    if isinstance(body, dict):
        body = {k: body.get(k) for k in ("outcome", "id", "verified", "errorId", "detail") if k in body}
    print(f"{label}: HTTP {status} {body}")


q = urllib.parse.urlencode([("pageSize", "20"), ("start", "1"), ("filter", "name:ALTALM*")])
s, g = call("GET", f"/api/grid/tests?{q}")
assert s == 200, (s, g)
test_id = g["rows"][0]["id"]
print("test", test_id, "existing params", len(params_of(test_id)))

stamp = time.strftime("%H%M%S")
a_name, b_name = f"ALTALM-P2E-{stamp}-a", f"ALTALM-P2E-{stamp}-b"
s, r = call("POST", f"/api/records/tests/{test_id}/parameters", {"name": a_name, "defaultValue": "v1", "description": "d1"})
show("create a", s, r)
a = r["id"]
s, r = call("POST", f"/api/records/tests/{test_id}/parameters", {"name": b_name})
show("create b", s, r)
b = r["id"]

rows = params_of(test_id)
print("a as read:", {k: rows[a].get(k) for k in ("name", "default-value", "description")})

# 1. rename + new default value with markup characters, baseline = raw values
s, r = call("PUT", f"/api/records/tests/{test_id}/parameters/{a}",
            {"name": a_name + "-r", "defaultValue": "a<b & c",
             "expectedValues": {"name": rows[a]["name"], "default-value": rows[a].get("default-value", [])}})
show("edit name+default", s, r)
rows = params_of(test_id)
print("a after:", {k: rows[a].get(k) for k in ("name", "default-value", "description")})

# 2. clear the description
s, r = call("PUT", f"/api/records/tests/{test_id}/parameters/{a}",
            {"description": "", "expectedValues": {"description": rows[a].get("description", [])}})
show("clear description", s, r)
rows = params_of(test_id)
print("a after clear:", {k: rows[a].get(k) for k in ("name", "default-value", "description")})

# 3. rename b onto a's name in another case -> expect REJECTED, nothing changed
s, r = call("PUT", f"/api/records/tests/{test_id}/parameters/{b}",
            {"name": (a_name + "-r").lower(), "expectedValues": {"name": rows[b]["name"]}})
show("rename onto duplicate", s, r)
print("b name still:", params_of(test_id)[b].get("name"))

# 4. stale baseline -> expect 409
s, r = call("PUT", f"/api/records/tests/{test_id}/parameters/{b}",
            {"defaultValue": "x", "expectedValues": {"default-value": ["not what it was"]}})
show("stale baseline", s, r)

# 5. wrong owning test -> expect 400
other = str(int(test_id) + 100000)
s, r = call("PUT", f"/api/records/tests/{other}/parameters/{b}", {"defaultValue": "x"})
show("wrong test", s, r)
print("b default still:", params_of(test_id)[b].get("default-value"))
