package ShieldBank;

import java.security.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Singleton pattern: the only path from the banking side to CityController. */
final class SecurityGateway {
    private static SecurityGateway instance;
    static synchronized SecurityGateway init(Database db) {
        if (instance == null) instance = new SecurityGateway(db);
        return instance;
    }

    record Session(String user, String role, long expires) {}
    private record Failures(int count, long since) {}

    final Database db;
    final AlertBus alerts = new AlertBus();
    final AlertBus.Recent recent = new AlertBus.Recent();
    final CityController city = new CityController();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, Failures> failures = new ConcurrentHashMap<>();
    private final KeyPair cityKey = newKey(), emergencyKey = newKey();
    private final Verifier cityVerifier = new Verifier.City(), emergencyVerifier = new Verifier.Emergency();

    private SecurityGateway(Database db) {
        this.db = db;
        alerts.subscribe(recent);
        alerts.subscribe(line -> System.out.println("ALERT " + line));
    }

    private static KeyPair newKey() {
        try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    String login(String user, String password, String client) {
        String key = client + "/" + user;
        long now = System.currentTimeMillis();
        Failures f = failures.get(key);
        if (f != null && f.count() >= 5 && now - f.since() < 60_000) throw new ApiException(429, "LOCKED_TRY_LATER");
        List<Map<String, Object>> rows = db.query("SELECT salt,hash,role FROM users WHERE username=?", user);
        String salt = rows.isEmpty() ? "none" : (String) rows.get(0).get("salt");
        String hash = Util.hashPassword(password, salt);
        // SpotBugs Dm: getBytes() without a charset relies on the platform default,
        // which is non-deterministic across environments for a security comparison.
        if (rows.isEmpty() || !MessageDigest.isEqual(hash.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                ((String) rows.get(0).get("hash")).getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            failures.merge(key, new Failures(1, now), (a, b) -> now - a.since() > 60_000 ? b : new Failures(a.count() + 1, now));
            alerts.publish("LOGIN_FAILED", "user=" + user + " from=" + client);
            throw new ApiException(401, "BAD_CREDENTIALS");
        }
        failures.remove(key);
        sessions.values().removeIf(s -> s.expires() < now);
        String token = Util.token(32);
        sessions.put(token, new Session(user, (String) rows.get(0).get("role"), now + 15 * 60_000));
        return token;
    }

    /** Role-based access control. */
    Session require(String token, String... roles) {
        Session s = token == null ? null : sessions.get(token);
        if (s == null || s.expires() < System.currentTimeMillis()) throw new ApiException(401, "LOGIN_REQUIRED");
        if (!Arrays.asList(roles).contains(s.role())) throw new ApiException(403, "ROLE_NOT_ALLOWED");
        return s;
    }

    void logout(String token) { if (token != null) sessions.remove(token); }

    /** Creates and signs a command. Callers must have authorised the user first. */
    Map<String, Object> issue(String user, String action, String target, boolean emergency) {
        Command c = new Command(user, action, target, System.currentTimeMillis(), Util.token(16));
        String sig = c.sign((emergency ? emergencyKey : cityKey).getPrivate());
        String result = submit(c, sig, emergency);
        return Util.map("result", result, "user", c.user(), "action", c.action(), "target", c.target(),
                "timestamp", c.timestamp(), "nonce", c.nonce(), "signature", sig);
    }

    String submit(Command c, String signature, boolean emergency) {
        try {
            (emergency ? emergencyVerifier : cityVerifier).check(c, signature, (emergency ? emergencyKey : cityKey).getPublic());
        } catch (ApiException e) {
            alerts.publish(e.getMessage(), c.action() + " " + c.target());
            db.audit("REJECTED " + e.getMessage() + " " + c.payload());
            throw e;
        }
        db.audit("ACCEPTED " + c.payload() + " sig=" + signature);
        return city.execute(c);
    }
}
