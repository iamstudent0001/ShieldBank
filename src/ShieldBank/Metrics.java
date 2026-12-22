package ShieldBank;

import java.util.*;

final class Metrics {
    private final Deque<long[]> samples = new ArrayDeque<>(); // {time ms, duration ns}
    private long total, rejected;

    synchronized void record(long nanos, int status) {
        total++;
        if (status >= 400) rejected++;
        samples.addLast(new long[]{System.currentTimeMillis(), nanos});
        if (samples.size() > 5000) samples.removeFirst();
    }

    synchronized Map<String, Object> snapshot() {
        long cut = System.currentTimeMillis() - 10_000;
        samples.removeIf(s -> s[0] < cut);
        long[] d = samples.stream().mapToLong(s -> s[1]).sorted().toArray();
        double avg = Arrays.stream(d).average().orElse(0) / 1e6;
        double p95 = d.length == 0 ? 0 : d[(int) Math.ceil(d.length * 0.95) - 1] / 1e6;
        return Util.map("total", total, "rejected", rejected, "requestsPerSecond", d.length / 10.0,
                "avgLatencyMs", Math.round(avg * 100) / 100.0, "p95LatencyMs", Math.round(p95 * 100) / 100.0);
    }
}
