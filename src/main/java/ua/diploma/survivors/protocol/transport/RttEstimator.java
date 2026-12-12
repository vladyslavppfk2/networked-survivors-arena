package ua.diploma.survivors.protocol.transport;

/**
 * Згладжена оцінка RTT і джитера.
 *
 * <p>Окремі виміри дуже «шумні»: один пакет постояв у черзі роутера — і замість 50 мс маємо 90.
 * Тому тримаємо експоненційне ковзне середнє (EWMA): кожен новий вимір зсуває оцінку лише на 10 %.
 * Так само рахуємо джитер — середнє відхилення виміру від поточної оцінки.
 */
public final class RttEstimator {

    private static final double ALPHA = 0.1;

    private double smoothedRttMillis;
    private double jitterMillis;
    private boolean hasSample;
    private long samples;

    public void addSample(double rttMillis) {
        if (rttMillis < 0) {
            return;
        }
        samples++;
        if (!hasSample) {
            // Перший вимір беремо як є — інакше оцінка довго «повзла» б від нуля.
            smoothedRttMillis = rttMillis;
            jitterMillis = rttMillis / 2;
            hasSample = true;
            return;
        }
        double deviation = Math.abs(rttMillis - smoothedRttMillis);
        smoothedRttMillis += ALPHA * (rttMillis - smoothedRttMillis);
        jitterMillis += ALPHA * (deviation - jitterMillis);
    }

    public boolean hasSample() {
        return hasSample;
    }

    public double rttMillis() {
        return smoothedRttMillis;
    }

    public double jitterMillis() {
        return jitterMillis;
    }

    public long samples() {
        return samples;
    }
}
