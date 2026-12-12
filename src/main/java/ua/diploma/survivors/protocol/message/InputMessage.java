package ua.diploma.survivors.protocol.message;

import java.util.ArrayList;
import java.util.List;
import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.packet.BitReader;
import ua.diploma.survivors.protocol.packet.BitWriter;

/**
 * Пакет вводу (NETWORK_PROTOCOL.md §4).
 *
 * <p>Головний трюк — надлишковість: у кожному пакеті їдуть не одна, а до чотирьох останніх
 * команд, яких сервер ще не підтвердив. UDP-пакет може загубитися, але щоб команда не дійшла
 * взагалі, мають загубитися чотири пакети поспіль. Платимо за це ~10 байтами на пакет.
 *
 * @param lastSnapshotTick тік останнього снапшота, який клієнт отримав (baseline для delta)
 * @param newestViewTick   тік, який клієнт відображав, коли створював найновішу команду
 * @param firstCommandSeq  номер першої команди в пакеті; решта йдуть підряд
 */
public record InputMessage(int lastSnapshotTick, int newestViewTick, int firstCommandSeq, List<InputCommand> commands) {

    public static final int MAX_COMMANDS = 4;

    public InputMessage {
        if (commands.isEmpty() || commands.size() > MAX_COMMANDS) {
            throw new IllegalArgumentException("commands: 1.." + MAX_COMMANDS);
        }
        commands = List.copyOf(commands);
    }

    /** Номер найновішої команди в пакеті. */
    public int lastCommandSeq() {
        return firstCommandSeq + commands.size() - 1;
    }

    public void write(BitWriter w) {
        w.writeBits(lastSnapshotTick, 32);
        w.writeBits(newestViewTick, 32);
        w.writeBits(firstCommandSeq, 32);
        w.writeUnsigned(commands.size(), 3);
        for (InputCommand c : commands) {
            w.writeSigned(c.moveX(), 8);
            w.writeSigned(c.moveY(), 8);
            w.writeUnsigned(c.aimAngle(), InputCommand.AIM_BITS);
            w.writeUnsigned(c.buttons(), 4);
            w.writeUnsigned(c.viewTickOffset(), 6);
        }
    }

    public static InputMessage read(BitReader r) {
        int lastSnapshotTick = r.readBits(32);
        int newestViewTick = r.readBits(32);
        int firstCommandSeq = r.readBits(32);
        int count = r.readBits(3);
        if (count < 1 || count > MAX_COMMANDS) {
            throw new ProtocolException("bad command count " + count);
        }
        List<InputCommand> commands = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            commands.add(new InputCommand(
                    r.readSigned(8),
                    r.readSigned(8),
                    r.readBits(InputCommand.AIM_BITS),
                    r.readBits(4),
                    r.readBits(6)));
        }
        return new InputMessage(lastSnapshotTick, newestViewTick, firstCommandSeq, commands);
    }
}
