package ShieldBank;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

public final class Main {
    private static SecurityGateway gw;
    private static Database db;
    private static final Metrics publicMetrics = new Metrics(), emergencyMetrics = new Metrics();
    private static final CryptoAdapter crypto = new CryptoAdapter();
    private static boolean defense;
    private static RateLimiter limiter;

    interface Route { Object handle(HttpExchange x, Map<String, String> p) throws Exception; }
    record Endpoint(String method, Route route) {}

    public static void main(String[] args) throws Exception {
        String host = env("HOST", "127.0.0.1");
        defense = !env("DEFENSE", "on").equalsIgnoreCase("off");
        limiter = new RateLimiter(Integer.parseInt(env("RATE_LIMIT", "20")));
        // Drop slow requests and responses (Slowloris). Must be set before the server class loads.
        if (defense) {
            System.setProperty("sun.net.httpserver.maxReqTime", "5");
            System.setProperty("sun.net.httpserver.maxRspTime", "10");
        }
        Files.createDirectories(Path.of("data", "exports"));
        db = new Database("data/ShieldBank.db");
        seed();
        gw = SecurityGateway.init(db);

        int publicPort = Integer.parseInt(env("PORT", "8080")); // Render assigns this via $PORT
        HttpServer pub = HttpServer.create(new InetSocketAddress(host, publicPort), 100);
        Map<String, Endpoint> api = new HashMap<>();
        api.put("/api/login", new Endpoint("POST", (x, p) -> Util.map("token", gw.login(need(p, "username", "[a-z]{1,20}"), need(p, "password", ".{1,100}"), ip(x)))));
        api.put("/api/logout", new Endpoint("POST", (x, p) -> { gw.logout(bearer(x)); return Util.map("ok", true); }));
        api.put("/api/customers", new Endpoint("GET", (x, p) -> customers(x, p)));
        api.put("/api/customers/add", new Endpoint("POST", Main::addCustomer));
        api.put("/api/customers/edit", new Endpoint("POST", Main::editCustomer));
        api.put("/api/customers/delete", new Endpoint("POST", Main::deleteCustomer));
        api.put("/api/pay", new Endpoint("POST", Main::pay));
        api.put("/api/crypto/topup", new Endpoint("POST", Main::topup));
        api.put("/api/meter", new Endpoint("POST", Main::meter));
        api.put("/api/city/command", new Endpoint("POST", (x, p) -> { gw.require(bearer(x), "resident", "operator"); return received(p, false); }));
        api.put("/api/dashboard", new Endpoint("GET", (x, p) -> dashboard(x)));
        api.put("/api/export", new Endpoint("POST", (x, p) -> export(x)));
        start(pub, api, publicMetrics, true, 16);

        // Emergency channel: its own port, thread pool, queue, signing key and metrics.
        int emergencyPort = Integer.parseInt(env("EMERGENCY_PORT", "8081")); // internal-only: Render's free plan routes just $PORT to the public internet
        HttpServer em = HttpServer.create(new InetSocketAddress(host, emergencyPort), 50);
        Map<String, Endpoint> eapi = new HashMap<>();
        eapi.put("/emergency/login", api.get("/api/login"));
        eapi.put("/emergency/override", new Endpoint("POST", (x, p) -> {
            var s = gw.require(bearer(x), "emergency");
            return gw.issue(s.user(), "OPEN_GATE", need(p, "target", "GATE-[0-9]{1,3}"), true);
        }));
        eapi.put("/emergency/telemetry", new Endpoint("GET", (x, p) -> Util.map("status", "UP", "devices", gw.city.state())));
        start(em, eapi, emergencyMetrics, false, 4);

        System.out.println("ShieldBank   http://" + host + ":" + publicPort + "   (defense " + (defense ? "ON" : "OFF") + ")");
        System.out.println("Emergency  http://" + host + ":" + emergencyPort + "   (internal only unless EMERGENCY_PORT is exposed)");
    }

    private static void start(HttpServer server, Map<String, Endpoint> routes, Metrics metrics, boolean web, int threads) {
        server.createContext("/", x -> serve(x, routes, metrics, web));
        server.setExecutor(new ThreadPoolExecutor(threads, threads, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(200), new ThreadPoolExecutor.CallerRunsPolicy()));
        server.start();
    }

    private static void serve(HttpExchange x, Map<String, Endpoint> routes, Metrics metrics, boolean web) throws IOException {
        long begin = System.nanoTime();
        int status = 200;
        String type = "application/json; charset=utf-8";
        byte[] body;
        try {
            String path = x.getRequestURI().getPath();
            if (web && defense && !limiter.allow(ip(x))) {
                if (Math.random() < 0.01) gw.alerts.publish("RATE_LIMITED", "from=" + ip(x));
                throw new ApiException(429, "TOO_MANY_REQUESTS");
            }
            if (web && path.equals("/")) {
                body = Files.readAllBytes(Path.of("web", "index.html"));
                type = "text/html; charset=utf-8";
            } else {
                Endpoint e = routes.get(path);
                if (e == null) throw new ApiException(404, "NOT_FOUND");
                if (!e.method().equals(x.getRequestMethod())) throw new ApiException(405, "METHOD_NOT_ALLOWED");
                String raw = x.getRequestURI().getRawQuery();
                if (e.method().equals("POST")) {
                    byte[] in = x.getRequestBody().readNBytes(4097);
                    if (in.length > 4096) throw new ApiException(413, "BODY_TOO_LARGE");
                    raw = new String(in, StandardCharsets.UTF_8);
                }
                body = Util.json(e.route().handle(x, form(raw))).getBytes(StandardCharsets.UTF_8);
            }
        } catch (ApiException e) {
            status = e.status;
            body = Util.json(Util.map("error", e.getMessage())).getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            System.err.println("ERROR " + e);
            status = 500;
            body = "{\"error\":\"INTERNAL_ERROR\"}".getBytes(StandardCharsets.UTF_8);
        }
        Headers h = x.getResponseHeaders();
        h.set("Content-Type", type);
        h.set("X-Content-Type-Options", "nosniff");
        h.set("X-Frame-Options", "DENY");
        h.set("Cache-Control", "no-store");
        h.set("Content-Security-Policy", "default-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'");
        try (x) {
            x.sendResponseHeaders(status, body.length);
            x.getResponseBody().write(body);
        } finally { metrics.record(System.nanoTime() - begin, status); }
    }

    private static Object customers(HttpExchange x, Map<String, String> p) {
        var s = gw.require(bearer(x), "resident", "operator");
        String cols = "SELECT id,name,surname,balance,bank_code,address,created,owner FROM customers ";
        if (s.role().equals("resident")) return db.query(cols + "WHERE owner=?", s.user());
        String q = p.getOrDefault("q", "");
        if (q.length() > 50) throw new ApiException(400, "INVALID_q");
        return db.query(cols + "WHERE instr(lower(name||' '||surname), lower(?))>0 OR ?='' ORDER BY id", q, q);
    }

    private static final String TEXT = "[\\p{L} .'-]{1,30}";

    private static Object addCustomer(HttpExchange x, Map<String, String> p) {
        var s = gw.require(bearer(x), "operator");
        db.update("INSERT INTO customers(name,surname,balance,bank_code,address,created) VALUES(?,?,?,?,?,?)",
                need(p, "name", TEXT), need(p, "surname", TEXT), number(p, "balance"), need(p, "bank_code", "[A-Z0-9]{1,10}"),
                need(p, "address", "[\\p{L}0-9 .,/-]{1,60}"), LocalDate.now().toString());
        db.audit("CUSTOMER_ADDED by=" + s.user());
        return Util.map("ok", true);
    }

    private static Object editCustomer(HttpExchange x, Map<String, String> p) {
        var s = gw.require(bearer(x), "operator");
        long id = number(p, "id");
        int n = db.update("UPDATE customers SET name=?,surname=?,bank_code=?,address=? WHERE id=?",
                need(p, "name", TEXT), need(p, "surname", TEXT), need(p, "bank_code", "[A-Z0-9]{1,10}"),
                need(p, "address", "[\\p{L}0-9 .,/-]{1,60}"), id);
        if (n == 0) throw new ApiException(404, "NO_SUCH_CUSTOMER");
        db.audit("CUSTOMER_EDITED id=" + id + " by=" + s.user());
        return Util.map("ok", true);
    }

    private static Object deleteCustomer(HttpExchange x, Map<String, String> p) {
        var s = gw.require(bearer(x), "operator");
        long id = number(p, "id");
        if (db.update("DELETE FROM customers WHERE id=?", id) == 0) throw new ApiException(404, "NO_SUCH_CUSTOMER");
        db.audit("CUSTOMER_DELETED id=" + id + " by=" + s.user());
        return Util.map("ok", true);
    }

    private static Object pay(HttpExchange x, Map<String, String> p) {
        var s = gw.require(bearer(x), "resident");
        String target = need(p, "target", "CHARGER-[0-9]{1,3}");
        long price = 5000; // fixed server-side: 50.00 TL
        if (db.update("UPDATE customers SET balance=balance-? WHERE owner=? AND balance>=?", price, s.user(), price) == 0)
            throw new ApiException(402, "INSUFFICIENT_BALANCE");
        db.audit("PAYMENT user=" + s.user() + " kurus=" + price);
        return gw.issue(s.user(), "UNLOCK_CHARGER", target, false);
    }

    private static Object topup(HttpExchange x, Map<String, String> p) {
        var s = gw.require(bearer(x), "resident");
        long milli = number(p, "milliCoins");
        if (milli < 1 || milli > 100_000) throw new ApiException(400, "INVALID_milliCoins");
        long value = crypto.convert(milli);
        db.update("UPDATE customers SET balance=balance+? WHERE owner=?", value, s.user());
        db.audit("CRYPTO_TOPUP (simulated) user=" + s.user() + " kurus=" + value);
        return Util.map("addedKurus", value);
    }

    private static Object meter(HttpExchange x, Map<String, String> p) {
        var s = gw.require(bearer(x), "operator");
        return gw.issue(s.user(), need(p, "action", "THROTTLE_METER|RESTORE_METER"), need(p, "target", "METER-[0-9]{1,3}"), false);
    }

    /** Accepts an already-signed command, so forgery and replay can be tested. */
    private static Object received(Map<String, String> p, boolean emergency) {
        Command c = new Command(need(p, "user", "[a-z]{1,20}"), need(p, "action", "[A-Z_]{1,30}"), need(p, "target", "[A-Z0-9-]{1,20}"),
                number(p, "timestamp"), need(p, "nonce", "[A-Za-z0-9_-]{10,40}"));
        return Util.map("result", gw.submit(c, need(p, "signature", "[A-Za-z0-9_-]{1,120}"), emergency));
    }

    private static Object dashboard(HttpExchange x) {
        gw.require(bearer(x), "operator");
        return Util.map("defense", defense, "public", publicMetrics.snapshot(), "emergency", emergencyMetrics.snapshot(),
                "devices", gw.city.state(), "alerts", gw.recent.list(), "auditIntact", db.auditIntact());
    }

    private static Object export(HttpExchange x) throws IOException {
        gw.require(bearer(x), "operator");
        String name = "ShieldBank-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")) + ".txt";
        StringBuilder out = new StringBuilder("ShieldBank export " + Instant.now() + "\n\n[metrics]\n"
                + publicMetrics.snapshot() + "\n\n[audit]\n");
        db.query("SELECT entry FROM audit ORDER BY id").forEach(r -> out.append(r.get("entry")).append('\n'));
        Files.writeString(Path.of("data", "exports", name), out);
        return Util.map("file", "data/exports/" + name);
    }

    private static void seed() throws IOException {
        if (!db.query("SELECT 1 FROM users LIMIT 1").isEmpty()) return;
        StringBuilder creds = new StringBuilder();
        for (String[] u : new String[][]{{"ali", "resident"}, {"admin", "operator"}, {"ambulance", "emergency"}}) {
            String password = Util.token(9), salt = Util.token(16);
            db.update("INSERT INTO users VALUES(?,?,?,?)", u[0], salt, Util.hashPassword(password, salt), u[1]);
            creds.append(u[0]).append(' ').append(password).append(' ').append(u[1]).append('\n');
        }
        db.update("INSERT INTO customers(name,surname,balance,bank_code,address,created,owner) VALUES(?,?,?,?,?,?,?)",
                "Ali", "Demir", 100_000, "TR001", "Kalkanli", LocalDate.now().toString(), "ali");
        Files.writeString(Path.of("data", "credentials.txt"), creds);
        System.out.println("First run. Demo accounts (also in data/credentials.txt):\n" + creds);
    }

    private static Map<String, String> form(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null || raw.isEmpty()) return m;
        try {
            for (String pair : raw.split("&")) {
                String[] kv = pair.split("=", 2);
                m.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
            }
        } catch (IllegalArgumentException e) { throw new ApiException(400, "BAD_ENCODING"); }
        return m;
    }

    /** Input validation by allow-list. */
    private static String need(Map<String, String> p, String key, String regex) {
        String v = p.get(key);
        if (v == null || v.length() > 200 || !v.matches(regex)) throw new ApiException(400, "INVALID_" + key);
        return v;
    }

    private static long number(Map<String, String> p, String key) { return Long.parseLong(need(p, key, "[0-9]{1,15}")); }
    private static String ip(HttpExchange x) { return x.getRemoteAddress().getAddress().getHostAddress(); }
    private static String bearer(HttpExchange x) {
        String h = x.getRequestHeaders().getFirst("Authorization");
        return h != null && h.startsWith("Bearer ") ? h.substring(7) : null;
    }
    private static String env(String k, String d) { return System.getenv().getOrDefault(k, d); }
}
