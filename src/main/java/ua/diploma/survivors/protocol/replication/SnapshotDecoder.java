package ua.diploma.survivors.protocol.replication;

import ua.diploma.survivors.protocol.message.SnapshotMessage;
import ua.diploma.survivors.protocol.packet.BitReader;

/**
 * Клієнтська половина delta compression: пам'ятає види світу з отриманих снапшотів
 * і розбирає нові відносно того, на який посилається сервер.
 *
 * <p>Цей клас використовує бот; у Unity-клієнті буде його C#-двійник з тією самою логікою.
 */
public final class SnapshotDecoder {

    private final SnapshotFormat format;
    private final ViewRing received = new ViewRing(ViewRing.DEFAULT_CAPACITY);
    private long missingBaseline;

    public SnapshotDecoder(SnapshotFormat format) {
        this.format = format;
    }

    /**
     * @return снапшот або {@code null}, якщо його baseline у нас уже/ще немає
     */
    public SnapshotMessage decode(BitReader r) {
        SnapshotCodec.Decoded decoded = SnapshotCodec.read(r, format, received::get);
        if (decoded == null) {
            missingBaseline++;
            return null;
        }
        received.put(decoded.message().serverTick(), decoded.view());
        return decoded.message();
    }

    public SnapshotFormat format() {
        return format;
    }

    /** Скільки снапшотів довелося викинути, бо не знайшовся baseline. */
    public long missingBaseline() {
        return missingBaseline;
    }
}
