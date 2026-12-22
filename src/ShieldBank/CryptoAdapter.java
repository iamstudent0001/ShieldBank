package ShieldBank;

/**
 * Adapter pattern: wraps an untrusted (simulated) cryptocurrency provider.
 * It receives no reference to the gateway, signing keys, database or CityController,
 * so it can only return an exchange amount (Confused Deputy defence).
 */
final class CryptoAdapter {
    interface ExchangeRate { long toKurus(long milliCoins); }

    private final ExchangeRate provider = milli -> milli * 50; // fake provider

    long convert(long milliCoins) {
        long value = provider.toKurus(milliCoins);
        if (value <= 0 || value > 100_000_000L) throw new ApiException(502, "PROVIDER_VALUE_REJECTED");
        return value;
    }
}
