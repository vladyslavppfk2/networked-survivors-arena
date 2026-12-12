package ua.diploma.survivors.backend.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Token bucket на кожну IP-адресу: «відро» вміщує {@code perMinute} запитів і рівномірно
 * наповнюється протягом хвилини. Живе в пам'яті — backend один, спільне сховище не потрібне.
 */
final class AuthRateLimitFilter extends OncePerRequestFilter {

    /** Коли адрес стає більше, викидаємо ті, чиє відро вже повне: вони нічим не відрізняються від нових. */
    private static final int CLEANUP_THRESHOLD = 10_000;

    private final int capacity;
    private final double tokensPerMilli;
    private final Clock clock;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    private record Bucket(double tokens, long updatedAt) {
    }

    AuthRateLimitFilter(int perMinute, Clock clock) {
        this.capacity = perMinute;
        this.tokensPerMilli = perMinute / 60_000.0;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!tryAcquire(request.getRemoteAddr())) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setHeader(HttpHeaders.RETRY_AFTER, "60");
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.getWriter().write("""
                    {"status":429,"title":"Too Many Requests","code":"RATE_LIMITED"}""");
            return;
        }
        chain.doFilter(request, response);
    }

    boolean tryAcquire(String address) {
        long now = clock.millis();
        if (buckets.size() > CLEANUP_THRESHOLD) {
            buckets.values().removeIf(b -> refill(b, now) >= capacity);
        }
        boolean[] allowed = new boolean[1];
        buckets.compute(address, (key, bucket) -> {
            double tokens = bucket == null ? capacity : refill(bucket, now);
            allowed[0] = tokens >= 1;
            return new Bucket(allowed[0] ? tokens - 1 : tokens, now);
        });
        return allowed[0];
    }

    private double refill(Bucket bucket, long now) {
        // Системний годинник інколи переводять назад; без max «відро» пішло б у мінус і адреса
        // лишилась би заблокованою, доки час не наздожене старе значення.
        long elapsed = Math.max(0, now - bucket.updatedAt());
        return Math.min(capacity, bucket.tokens() + elapsed * tokensPerMilli);
    }
}
