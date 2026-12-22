package ShieldBank;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Fixed one-second window per client address. */
final class RateLimiter {
    private final int limit;
    private final Map<String, long[]> windows = new ConcurrentHashMap<>();
    RateLimiter(int limit) { this.limit = limit; }

    boolean allow(String client) {
        long second = System.currentTimeMillis() / 1000;
        long[] w = windows.compute(client, (k, v) -> v == null || v[0] != second ? new long[]{second, 1} : new long[]{second, v[1] + 1});
        if (windows.size() > 10_000) windows.values().removeIf(v -> v[0] != second);
        return w[1] <= limit;
    }
}
