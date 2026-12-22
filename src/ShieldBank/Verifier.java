package ShieldBank;

import java.security.PublicKey;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Template Method: every channel runs the same ordered checks; subclasses decide what is allowed. */
abstract class Verifier {
    private static final long WINDOW_MS = 30_000;
    private static final Map<String, Long> NONCES = new ConcurrentHashMap<>();

    final void check(Command c, String signature, PublicKey key) {
        if (!c.verify(signature, key)) throw new ApiException(401, "BAD_SIGNATURE");
        long now = System.currentTimeMillis();
        if (Math.abs(now - c.timestamp()) > WINDOW_MS) throw new ApiException(401, "EXPIRED_COMMAND");
        if (!allowed(c.action(), c.target())) throw new ApiException(403, "ACTION_NOT_ALLOWED");
        NONCES.values().removeIf(t -> now - t > 2 * WINDOW_MS);
        if (NONCES.putIfAbsent(c.nonce(), now) != null) throw new ApiException(409, "REPLAY_DETECTED");
    }

    abstract boolean allowed(String action, String target);

    static final class City extends Verifier {
        boolean allowed(String a, String t) {
            return switch (a) {
                case "UNLOCK_CHARGER" -> t.matches("CHARGER-[0-9]{1,3}");
                case "THROTTLE_METER", "RESTORE_METER" -> t.matches("METER-[0-9]{1,3}");
                default -> false;
            };
        }
    }

    static final class Emergency extends Verifier {
        boolean allowed(String a, String t) { return a.equals("OPEN_GATE") && t.matches("GATE-[0-9]{1,3}"); }
    }
}
