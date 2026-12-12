package ua.diploma.survivors.backend.common;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.UUID;

/**
 * UUID версії 7: старші 48 біт — час у мілісекундах, решта випадкова. Такі ключі зростають
 * з часом, тому нові рядки лягають у кінець B-tree індексу, а не розкидаються по ньому.
 */
public final class UuidV7 {

    private static final SecureRandom RANDOM = new SecureRandom();

    private UuidV7() {
    }

    public static UUID next(Clock clock) {
        long high = (clock.millis() << 16) | 0x7000 | RANDOM.nextInt(1 << 12);
        long low = (RANDOM.nextLong() >>> 2) | 0x8000_0000_0000_0000L;
        return new UUID(high, low);
    }
}
