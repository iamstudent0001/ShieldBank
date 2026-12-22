#!/usr/bin/env python3
"""Security and function checks. Start the app first, then run from the project folder: python3 test.py"""
import json, sqlite3, time, urllib.request, urllib.parse, urllib.error
B, E = "http://127.0.0.1:8080", "http://127.0.0.1:8081"
creds = {l.split()[0]: l.split()[1] for l in open("data/credentials.txt")}
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
def call(url, data=None, token=None):
    time.sleep(0.06)
    r = urllib.request.Request(url, urllib.parse.urlencode(data).encode() if data is not None else None)
    if token: r.add_header("Authorization", "Bearer " + token)
    t = time.perf_counter()
    try:
        with opener.open(r, timeout=5) as s: code, body = s.status, s.read()
    except urllib.error.HTTPError as e: code, body = e.code, e.read()
    return code, json.loads(body), (time.perf_counter() - t) * 1000
failed = 0
def check(name, ok, extra=""):
    global failed
    failed += not ok
    print(("PASS " if ok else "FAIL ") + name, extra)
def login(u, base=B + "/api"): return call(base + "/login", {"username": u, "password": creds[u]})[1]["token"]
ali, admin, amb = login("ali"), login("admin"), login("ambulance", E + "/emergency")
code, cmd, ms = call(B + "/api/pay", {"target": "CHARGER-1"}, ali)
check("pay and unlock charger", code == 200, f"{ms:.1f} ms")
signed = {k: v for k, v in cmd.items() if k != "result"}
code, j, _ = call(B + "/api/city/command", signed, ali); check("replay blocked", code == 409, j)
code, j, _ = call(B + "/api/city/command", dict(signed, target="CHARGER-2"), ali); check("tampering blocked", code == 401, j)
code, j, _ = call(B + "/api/meter", {"action": "THROTTLE_METER", "target": "METER-1"}, ali); check("privilege escalation blocked", code == 403, j)
code, j, _ = call(B + "/api/dashboard"); check("no token blocked", code == 401, j)
code, j, _ = call(B + "/api/login", {"username": "admin", "password": "' OR '1'='1"}); check("SQL injection login blocked", code == 401, j)
code, j, _ = call(B + "/api/customers?q=" + urllib.parse.quote("' OR '1'='1"), token=admin); check("SQL injection search returns nothing", code == 200 and j == [], j)
code, j, _ = call(E + "/emergency/override", {"target": "GATE-1"}, ali); check("resident cannot use emergency override", code == 403, j)
code, j, ms = call(E + "/emergency/override", {"target": "GATE-1"}, amb); check("ambulance opens gate", code == 200, f"{ms:.1f} ms")
code, j, _ = call(B + "/api/customers/add", {"name": "<script>", "surname": "x", "balance": "1", "bank_code": "A", "address": "A"}, admin); check("script input rejected", code == 400, j)
code, j, _ = call(B + "/api/export", {}, admin); check("export txt", code == 200, j)
code, j, _ = call(B + "/api/dashboard", token=admin); check("audit log intact", j["auditIntact"] is True)
db = sqlite3.connect("data/ShieldBank.db"); old = db.execute("SELECT entry FROM audit WHERE id=1").fetchone()[0]
db.execute("UPDATE audit SET entry=? WHERE id=1", (old + "x",)); db.commit()
code, j, _ = call(B + "/api/dashboard", token=admin); check("audit tampering detected", j["auditIntact"] is False)
db.execute("UPDATE audit SET entry=? WHERE id=1", (old,)); db.commit()
codes = []
for _ in range(60):
    try: opener.open(B + "/", timeout=5).read(); codes.append(200)
    except urllib.error.HTTPError as e: codes.append(e.code)
check("flood is rate limited", 429 in codes, f"{codes.count(429)}/60 refused")
code, j, ms = call(E + "/emergency/telemetry"); check("emergency telemetry still up", code == 200, f"{ms:.1f} ms")
print("failed:", failed); raise SystemExit(1 if failed else 0)
