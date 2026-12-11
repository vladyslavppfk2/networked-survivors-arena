package ua.diploma.survivors.server.session;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import ua.diploma.survivors.protocol.message.HandshakeMessages;

/**
 * Stateless cookie для handshake (NETWORK_PROTOCOL.md §3.1).
 *
 * <p>Проблема: на CONNECT_REQUEST хочеться відповісти, але не хочеться нічого запам'ятовувати —
 * інакше будь-хто може засипати нас запитами з тисяч вигаданих адрес і з'їсти пам'ять.
 *
 * <p>Рішення: шлемо клієнту «печиво» — HMAC від його адреси і поточного часу, підписаний нашим
 * секретом. Пам'ятати його не треба: коли клієнт поверне cookie, ми просто порахуємо HMAC ще раз
 * і порівняємо. Підробити cookie без секрету неможливо, а отримати його можна, лише якщо
 * ти справді сидиш на тій адресі, з якої питав.
 *
 * <p>Секрет генерується при старті і живе лише в пам'яті: після перезапуску старі cookie
 * автоматично стають недійсними, і це нормально — вони й так живуть 10 секунд.
 *
 * <p>Не потокобезпечний (через {@link Mac}); використовується лише з потоку net-io.
 */
final class HandshakeCookies {

    static final long VALIDITY_MILLIS = 10_000;
    private static final int MAC_BYTES = 16;

    private final Mac mac;

    HandshakeCookies(SecureRandom random) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        try {
            mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    byte[] issue(InetSocketAddress client, long nowMillis) {
        ByteBuffer cookie = ByteBuffer.allocate(HandshakeMessages.COOKIE_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        cookie.put(sign(client, nowMillis));
        cookie.putLong(nowMillis);
        return cookie.array();
    }

    boolean verify(byte[] cookie, InetSocketAddress client, long nowMillis) {
        if (cookie.length != HandshakeMessages.COOKIE_SIZE) {
            return false;
        }
        long issuedAt = ByteBuffer.wrap(cookie, MAC_BYTES, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
        // Невеликий допуск у майбутнє — на випадок, якщо системний годинник трохи смикнувся.
        if (nowMillis - issuedAt > VALIDITY_MILLIS || issuedAt - nowMillis > 1_000) {
            return false;
        }
        byte[] expected = sign(client, issuedAt);
        byte[] actual = new byte[MAC_BYTES];
        System.arraycopy(cookie, 0, actual, 0, MAC_BYTES);
        // Порівняння за сталий час, щоб не підказувати атакуючому, скільки байтів він угадав.
        return MessageDigest.isEqual(expected, actual);
    }

    private byte[] sign(InetSocketAddress client, long timestamp) {
        mac.update(client.getAddress().getAddress());
        mac.update((byte) (client.getPort() >>> 8));
        mac.update((byte) client.getPort());
        mac.update(ByteBuffer.allocate(8).putLong(timestamp).array());
        byte[] full = mac.doFinal();
        byte[] truncated = new byte[MAC_BYTES];
        System.arraycopy(full, 0, truncated, 0, MAC_BYTES);
        return truncated;
    }
}
