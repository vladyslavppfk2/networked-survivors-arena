package ua.diploma.survivors.protocol.message;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import ua.diploma.survivors.protocol.ProtocolException;

/**
 * Дрібні помічники для байт-вирівняних повідомлень.
 *
 * <p>ByteBuffer сам кидає BufferUnderflowException при нестачі даних, але для нас
 * «замало байтів» — це звичайний зламаний пакет, тож перетворюємо все на {@link ProtocolException},
 * щоб приймаюча сторона ловила один тип винятку.
 */
final class Payloads {

    private Payloads() {
    }

    static void need(ByteBuffer buf, int bytes) {
        if (buf.remaining() < bytes) {
            throw new ProtocolException("payload too short: need " + bytes + ", have " + buf.remaining());
        }
    }

    static int u8(ByteBuffer buf) {
        need(buf, 1);
        return Byte.toUnsignedInt(buf.get());
    }

    static int u16(ByteBuffer buf) {
        need(buf, 2);
        return Short.toUnsignedInt(buf.getShort());
    }

    static int i32(ByteBuffer buf) {
        need(buf, 4);
        return buf.getInt();
    }

    static long i64(ByteBuffer buf) {
        need(buf, 8);
        return buf.getLong();
    }

    static float f32(ByteBuffer buf) {
        need(buf, 4);
        return buf.getFloat();
    }

    static byte[] bytes(ByteBuffer buf, int length) {
        need(buf, length);
        byte[] out = new byte[length];
        buf.get(out);
        return out;
    }

    /** Рядок: 1 байт довжини + UTF-8. Довжина в байтах, не в символах (кирилиця — по 2 байти). */
    static void putShortString(ByteBuffer buf, String value) {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > 255) {
            throw new IllegalArgumentException("string too long: " + utf8.length + " bytes");
        }
        buf.put((byte) utf8.length);
        buf.put(utf8);
    }

    static String shortString(ByteBuffer buf) {
        int length = u8(buf);
        return new String(bytes(buf, length), StandardCharsets.UTF_8);
    }
}
