package ShieldBank;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Simulated operational-technology layer. Accepts only verified commands. */
final class CityController {
    private final Map<String, String> devices = new ConcurrentHashMap<>();

    String execute(Command c) {
        String state = switch (c.action()) {
            case "UNLOCK_CHARGER" -> "UNLOCKED";
            case "THROTTLE_METER" -> "THROTTLED";
            case "RESTORE_METER" -> "NORMAL";
            case "OPEN_GATE" -> "OPEN";
            default -> throw new ApiException(403, "ACTION_NOT_ALLOWED");
        };
        devices.put(c.target(), state);
        return c.target() + " is now " + state;
    }

    Map<String, String> state() { return new TreeMap<>(devices); }
}
