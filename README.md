# ShieldBank Smart City (CNG 416 prototype)

## Run on Kali
    sudo apt update && sudo apt install -y default-jdk libxerial-sqlite-jdbc-java
    unzip ShieldBank-app.zip && cd ShieldBank
    sh run.sh
Open http://127.0.0.1:8080. Passwords are generated on first run: data/credentials.txt
Accounts: ali (resident), admin (operator), ambulance (emergency, API only on port 8081).
Reset everything: delete the data folder.

## Check the controls
    python3 test.py        (in a second terminal, with the app running normally)

## Settings
    HOST=192.168.56.10 sh run.sh   listen on a VM's host-only address
    RATE_LIMIT=50 sh run.sh        requests per second per client (default 20)
    DEFENSE=off sh run.sh          disables rate limiting and slow-request timeouts (for "before" tests)

## Pentest plan (only against your own VM, on a host-only network)
Replace TARGET with your VM's address. Run each flood with DEFENSE=off, then on.

| Test | Command | Record |
|---|---|---|
| Port scan | nmap -sV -p 8080,8081 TARGET | open services |
| HTTP flood | ab -n 20000 -c 200 http://TARGET:8080/ | requests/s, latency, failures |
| Slowloris | slowhttptest -H -c 500 -r 100 -l 60 -u http://TARGET:8080/ | service availability |
| SYN flood | sudo timeout 30 hping3 -S --flood -p 8080 TARGET | needs OS-level defense (SYN cookies, firewall) |
| SQL injection | sqlmap -u "http://TARGET:8080/api/login" --data "username=admin&password=x" | findings |
| Emergency during flood | while true; do curl -s -o /dev/null -m 2 -w "%{http_code} %{time_total}\n" http://TARGET:8081/emergency/telemetry; sleep 1; done | share of 200 replies, time |
| Replay / forgery | resend a /api/pay response to /api/city/command | 409 / 401 |
| Packet capture | Wireshark on the host-only interface | traces |
| Static analysis | SpotBugs or Semgrep on src/ | one flaw and its fix |

## Design
- Singleton: SecurityGateway      - Command: Command (Ed25519, timestamp, nonce)
- Template Method: Verifier       - Adapter: CryptoAdapter
- Observer: AlertBus

## Known limitations (state these honestly in the report)
- Plain HTTP: passwords and tokens are visible in captures. Add TLS (e.g. an nginx reverse proxy) before cloud deployment.
- Both channels and the simulated CityController share one process and machine; isolation is logical, not physical.
- The emergency port has no rate limiter; a flood aimed at it, or at the network or CPU, can still affect it.
- Keys, sessions and nonces are in memory and reset on restart.
- The audit hash chain detects edits, but not removal of the newest rows or a full rewrite by someone with database access.
- Crypto provider and city devices are simulated.
- The automatic email watcher (bonus) is not included; only the timestamped .txt export is.

## Deploying on Render

1. Push this folder to a **GitHub repo** (see steps below if you don't have one yet).
2. On render.com: **New → Web Service** → connect that repo.
3. Environment: **Docker** (Render auto-detects the `Dockerfile`).
4. Leave the Port field as default — the app reads Render's `$PORT` automatically.
5. Click **Create Web Service**. Render builds and deploys it; you get a public URL like
   `https://ShieldBank-xxxx.onrender.com`.
6. First boot can take ~30 s (free tier) or may "sleep" after inactivity and take a few seconds to wake on the next request — expect that in your latency measurements and note it in the report.

### Limitation to state in your report
Render's free web service only routes the public internet to **one** port (`$PORT`).
The emergency channel (port 8081 locally) is therefore **not reachable from the public internet** in this deployment — only from inside the container/network. This is actually consistent with the assignment's intent (the emergency/OT channel should not be as exposed as the public payment portal), but say explicitly that your DoS test can only target the public port in this deployment, not both.

### Pushing this folder to GitHub (if you don't have a repo yet)
    cd ShieldBank
    git init
    git add -A
    git commit -m "ShieldBank prototype"
    git branch -M main
    git remote add origin https://github.com/<your-username>/<repo-name>.git
    git push -u origin main
(Create the empty repo first at github.com/new, without a README, so the push isn't rejected.)

## Static analysis (SpotBugs 4.8.6, -effort:max -low)

Ran against the compiled classes. Three findings; two were real and patched, one was reviewed and dismissed as a false positive.

| Finding | Class | Verdict | Fix |
|---|---|---|---|
| OBL: resource not cleaned up on checked exception | Database.prepare() | Real — if `setObject()` throws after `prepareStatement()` succeeds, the `PreparedStatement` leaked | Wrapped in try/catch, closes the statement before rethrowing |
| Dm: reliance on default platform encoding (`getBytes()`) | SecurityGateway.login() | Real — non-deterministic charset on a security-sensitive hash comparison | Explicit `StandardCharsets.UTF_8` on both sides |
| SQL: prepared statement built from a non-constant String | Main.customers() | False positive — the only runtime-built parts are fixed string **literals** (`SELECT ... FROM customers`, `WHERE ...`); all actual user input is passed as bound `?` parameters, never concatenated into SQL text | No change; documented as reviewed |

Before: `M X OBL`, `H I Dm`, `L S SQL` (3 findings).
After: `L S SQL` only (1 finding, the reviewed false positive).
Verified the full `test.py` suite (15/15) still passes after the fix.

To reproduce: download SpotBugs 4.8.6, then from the project root:
```
javac -d out src/ShieldBank/*.java
spotbugs -textui -effort:max -low -auxclasspath "/usr/share/java/sqlite-jdbc.jar:/usr/share/java/slf4j-api.jar" out
```
