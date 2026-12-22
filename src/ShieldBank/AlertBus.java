package ShieldBank;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/** Observer pattern: security events are pushed to every registered listener. */
final class AlertBus {
    interface Listener { void onAlert(String line); }
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    void subscribe(Listener l) { listeners.add(l); }
    void publish(String type, String detail) {
        String line = Instant.now() + " " + type + " " + detail.replaceAll("[\\r\\n]", " ");
        listeners.forEach(l -> l.onAlert(line));
    }

    static final class Recent implements Listener {
        private final Deque<String> lines = new ArrayDeque<>();
        public synchronized void onAlert(String line) {
            lines.addFirst(line);
            if (lines.size() > 30) lines.removeLast();
        }
        synchronized List<String> list() { return new ArrayList<>(lines); }
    }
}
