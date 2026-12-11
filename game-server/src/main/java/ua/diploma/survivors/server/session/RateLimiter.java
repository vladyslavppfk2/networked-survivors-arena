package ua.diploma.survivors.server.session;

import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;

/**
 * Обмеження кількості пакетів з однієї адреси — «token bucket».
 *
 * <p>У кожної адреси є відро на N жетонів, яке наповнюється зі швидкістю N жетонів за секунду.
 * Кожен пакет забирає один жетон; порожнє відро — пакет відкидаємо. Чесний клієнт шле
 * ~30 INPUT + 2 PING на секунду, тож ліміт 120 ним ніколи не досягається, а флуд зрізається.
 *
 * <p>Використовується лише з потоку net-io, тому звичайний HashMap.
 */
final class RateLimiter {

    private static final long CLEANUP_INTERVAL_NANOS = 10_000_000_000L;

    private final double tokensPerSecond;
    private final Map<InetSocketAddress, Bucket> buckets = new HashMap<>();
    private long lastCleanupNanos;

    private static final class Bucket {
        double tokens;
        long lastRefillNanos;
    }

    RateLimiter(int packetsPerSecond) {
        this.tokensPerSecond = packetsPerSecond;
    }

    boolean tryAcquire(InetSocketAddress address, long nowNanos) {
        cleanupIfDue(nowNanos);
        Bucket bucket = buckets.get(address);
        if (bucket == null) {
            bucket = new Bucket();
            bucket.tokens = tokensPerSecond;
            bucket.lastRefillNanos = nowNanos;
            buckets.put(address, bucket);
        }
        double elapsedSeconds = (nowNanos - bucket.lastRefillNanos) / 1e9;
        bucket.tokens = Math.min(tokensPerSecond, bucket.tokens + elapsedSeconds * tokensPerSecond);
        bucket.lastRefillNanos = nowNanos;
        if (bucket.tokens < 1) {
            return false;
        }
        bucket.tokens -= 1;
        return true;
    }

    /** Адреси, від яких давно нічого не було, викидаємо, щоб мапа не росла вічно. */
    private void cleanupIfDue(long nowNanos) {
        if (nowNanos - lastCleanupNanos < CLEANUP_INTERVAL_NANOS) {
            return;
        }
        lastCleanupNanos = nowNanos;
        buckets.values().removeIf(b -> nowNanos - b.lastRefillNanos > CLEANUP_INTERVAL_NANOS);
    }
}
