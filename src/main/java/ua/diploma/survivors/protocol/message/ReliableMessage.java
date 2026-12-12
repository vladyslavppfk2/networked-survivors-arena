package ua.diploma.survivors.protocol.message;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import ua.diploma.survivors.protocol.ProtocolException;

/**
 * Одне надійне повідомлення і формат пакета RELIABLE, в якому вони їздять (NETWORK_PROTOCOL.md §7).
 *
 * @param id   порядковий номер на з'єднанні (u16, з переповненням); за ним приймач
 *             відкидає дублікати і відновлює порядок
 * @param type див. {@link ReliableMessageType}
 * @param data вміст; формат залежить від типу
 */
public record ReliableMessage(int id, int type, byte[] data) {

    /** id(2) + type(1) + length(2) */
    public static final int OVERHEAD = 5;
    public static final int MAX_PER_PACKET = 32;

    public int encodedSize() {
        return OVERHEAD + data.length;
    }

    public static void writePacket(ByteBuffer buf, List<ReliableMessage> messages) {
        if (messages.isEmpty() || messages.size() > MAX_PER_PACKET) {
            throw new IllegalArgumentException("messages: 1.." + MAX_PER_PACKET);
        }
        buf.put((byte) messages.size());
        for (ReliableMessage m : messages) {
            buf.putShort((short) m.id());
            buf.put((byte) m.type());
            buf.putShort((short) m.data().length);
            buf.put(m.data());
        }
    }

    public static List<ReliableMessage> readPacket(ByteBuffer buf) {
        int count = Payloads.u8(buf);
        if (count < 1 || count > MAX_PER_PACKET) {
            throw new ProtocolException("bad reliable message count " + count);
        }
        List<ReliableMessage> messages = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int id = Payloads.u16(buf);
            int type = Payloads.u8(buf);
            int length = Payloads.u16(buf);
            messages.add(new ReliableMessage(id, type, Payloads.bytes(buf, length)));
        }
        return messages;
    }
}
