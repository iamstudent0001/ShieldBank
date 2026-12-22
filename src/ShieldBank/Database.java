package ShieldBank;

import java.sql.*;
import java.util.*;

/** All SQL uses PreparedStatement parameters; user input is never concatenated into a query. */
final class Database {
    private final Connection db;

    Database(String file) throws SQLException {
        db = DriverManager.getConnection("jdbc:sqlite:" + file);
        try (Statement s = db.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS users(username TEXT PRIMARY KEY, salt TEXT, hash TEXT, role TEXT)");
            s.execute("CREATE TABLE IF NOT EXISTS customers(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, surname TEXT,"
                    + " balance INTEGER CHECK(balance>=0), bank_code TEXT, address TEXT, created TEXT, owner TEXT UNIQUE)");
            s.execute("CREATE TABLE IF NOT EXISTS audit(id INTEGER PRIMARY KEY AUTOINCREMENT, entry TEXT, prev TEXT, hash TEXT)");
        }
    }

    // SpotBugs OBL: prepareStatement() succeeding but a later setObject() throwing
    // left the PreparedStatement unclosed (a real connection/statement leak under
    // malformed input types). Fixed by closing it on any exception before rethrowing.
    private PreparedStatement prepare(String sql, Object... args) throws SQLException {
        PreparedStatement p = db.prepareStatement(sql);
        try {
            for (int i = 0; i < args.length; i++) p.setObject(i + 1, args[i]);
            return p;
        } catch (RuntimeException | SQLException e) {
            p.close();
            throw e;
        }
    }

    synchronized List<Map<String, Object>> query(String sql, Object... args) {
        try (PreparedStatement p = prepare(sql, args); ResultSet r = p.executeQuery()) {
            List<Map<String, Object>> rows = new ArrayList<>();
            ResultSetMetaData md = r.getMetaData();
            while (r.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= md.getColumnCount(); i++) row.put(md.getColumnLabel(i), r.getObject(i));
                rows.add(row);
            }
            return rows;
        } catch (SQLException e) { throw new IllegalStateException(e); }
    }

    synchronized int update(String sql, Object... args) {
        try (PreparedStatement p = prepare(sql, args)) { return p.executeUpdate(); }
        catch (SQLException e) { throw new IllegalStateException(e); }
    }

    /** Hash-chained audit log: changing any earlier row breaks verification. */
    synchronized void audit(String entry) {
        List<Map<String, Object>> last = query("SELECT hash FROM audit ORDER BY id DESC LIMIT 1");
        String prev = last.isEmpty() ? "GENESIS" : (String) last.get(0).get("hash");
        String line = java.time.Instant.now() + " " + entry;
        update("INSERT INTO audit(entry,prev,hash) VALUES(?,?,?)", line, prev, Util.sha256(prev + line));
    }

    synchronized boolean auditIntact() {
        String prev = "GENESIS";
        for (Map<String, Object> r : query("SELECT entry,prev,hash FROM audit ORDER BY id")) {
            if (!prev.equals(r.get("prev")) || !Util.sha256(prev + r.get("entry")).equals(r.get("hash"))) return false;
            prev = (String) r.get("hash");
        }
        return true;
    }
}
