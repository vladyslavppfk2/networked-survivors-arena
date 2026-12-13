package ua.diploma.survivors.protocol.replication;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.SplittableRandom;
import java.util.TreeSet;
import ua.diploma.survivors.protocol.PacketType;
import ua.diploma.survivors.protocol.message.GameEvent;
import ua.diploma.survivors.protocol.message.InputCommand;
import ua.diploma.survivors.protocol.message.InputMessage;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PlayerState;
import ua.diploma.survivors.protocol.packet.BitWriter;
import ua.diploma.survivors.protocol.packet.PacketBuilder;
import ua.diploma.survivors.protocol.packet.PacketHeader;

/**
 * Еталонні пакети для C#-клієнта: байти, записані цим кодом, і те, що з них має вийти.
 *
 * <p>Протокол реалізовано двічі — на Java і на C#. Ці файли не дають реалізаціям розійтися:
 * тест клієнта розбирає ті самі байти і порівнює результат. Запуск: {@code gradlew generateSnapshotVectors}.
 */
public final class SnapshotVectors {

    public static final Path FILE = Path.of("shared-protocol", "test-vectors", "snapshots.json");

    /** Ланцюжок у кожному форматі: повний снапшот і чотири дельти, кожна від попереднього. */
    private static final int SNAPSHOTS = 5;

    private SnapshotVectors() {
    }

    public static void main(String[] args) throws IOException {
        Files.createDirectories(FILE.getParent());
        Files.writeString(FILE, generate());
        System.out.println("Written " + FILE.toAbsolutePath());
    }

    public static String generate() {
        StringBuilder json = new StringBuilder("{\n  \"inputPacket\": \"").append(inputPacket()).append("\",\n  \"cases\": [\n");
        for (int f = 0; f < 4; f++) {
            SnapshotFormat format = new SnapshotFormat((f & 1) != 0, (f & 2) != 0);
            json.append("    {\"quantized\": ").append(format.quantized())
                    .append(", \"projectileEvents\": ").append(format.projectileEvents()).append(", \"snapshots\": [\n");
            SplittableRandom random = new SplittableRandom(f);
            WorldView previous = WorldView.empty();
            for (int s = 1; s <= SNAPSHOTS; s++) {
                WorldView target = nextWorld(random, format, previous);
                json.append("      {\"tick\": ").append(s * 2)
                        .append(", \"hex\": \"").append(encode(format, previous, target, s)).append('"');
                for (EntityKind kind : EntityKind.values()) {
                    json.append(", \"").append(kind.name().toLowerCase()).append("\": ").append(flatten(target.table(kind)));
                }
                json.append(s == SNAPSHOTS ? "}\n" : "},\n");
                previous = target;
            }
            json.append(f == 3 ? "    ]}\n" : "    ]},\n");
        }
        return json.append("  ]\n}\n").toString();
    }

    private static String inputPacket() {
        PacketBuilder builder = new PacketBuilder();
        builder.begin(new PacketHeader(PacketType.INPUT, 0xCAFEBABE, 65535, 7, 0x80000001));
        BitWriter bits = builder.bits();
        new InputMessage(1234, 1230, 99, List.of(
                new InputCommand(-127, 127, 4095, InputCommand.FIRE, 3),
                new InputCommand(0, -1, 0, 0, 0))).write(bits);
        builder.endBits(bits);
        int length = builder.seal();
        return HexFormat.of().formatHex(builder.array(), 0, length);
    }

    private static String encode(SnapshotFormat format, WorldView baseline, WorldView target, int s) {
        byte[] buffer = new byte[64 * 1024];
        BitWriter w = new BitWriter(buffer, 0, buffer.length);
        SnapshotCodec.writeHeader(w, s * 2, (s - 1) * 2, 40 + s, 65534);
        SnapshotCodec.writePlayers(w, format, List.of(
                new PlayerState(0, 1, 1.5f, -2.25f, 6f, -3f, 1024, 77, 120, PlayerState.STATE_ALIVE, 3, 4, 15),
                new PlayerState(3, 4, -10.5f, 49.75f, 0f, 0.5f, 4095, 0, 100, PlayerState.STATE_DOWNED, 63, 65535, 5)), 0);
        SnapshotCodec.writeEvents(w, List.of(
                new GameEvent.ProjectileSpawned(513, 63, 1, 12.5f, -7.25f, 2048, 88, 2),
                new GameEvent.ProjectileDespawned(513, GameEvent.ProjectileDespawned.EXPIRED),
                new GameEvent.Hit(false, 300, 4095, true),
                new GameEvent.EnemyKilled(300, 3),
                new GameEvent.PlayerDowned(1),
                new GameEvent.PlayerRevived(2),
                new GameEvent.PlayerDied(3),
                new GameEvent.Hitscan(1, 512, 11.25f),
                new GameEvent.MeleeSwing(2, 3000)));
        for (EntityKind kind : SnapshotCodec.sections(format)) {
            EntityDiff diff = new EntityDiff(kind);
            diff.compute(baseline.table(kind), target.table(kind), target.table(kind), format);
            diff.selectAll();
            SnapshotCodec.writeSection(w, format, baseline.table(kind), target.table(kind), diff,
                    new EntityTable(kind, 16));
        }
        return HexFormat.of().formatHex(buffer, 0, w.flush());
    }

    /** Частина сутностей лишається як була, частина рухається, частина зникає, і з'являються нові. */
    private static WorldView nextWorld(SplittableRandom random, SnapshotFormat format, WorldView previous) {
        WorldView world = new WorldView();
        for (EntityKind kind : SnapshotCodec.sections(format)) {
            EntityTable old = previous.table(kind);
            EntityTable table = world.table(kind);
            TreeSet<Integer> slots = new TreeSet<>();
            for (int i = 0; i < old.size(); i++) {
                if (random.nextInt(4) != 0) {
                    slots.add(old.slot(i));
                }
            }
            for (int i = 0; i < 6; i++) {
                // Малі, середні і великі пропуски між слотами — усі три гілки IndexDelta.
                slots.add(random.nextInt(i < 3 ? 20 : i < 5 ? 300 : 4096));
            }
            for (int slot : slots) {
                int o = old.indexOf(slot);
                if (o >= 0 && random.nextInt(3) == 0) {
                    table.addFrom(old, o);
                    continue;
                }
                int index = o >= 0
                        ? table.beginAdd(slot, old.generation(o), old.tag(o))
                        : table.beginAdd(slot, random.nextInt(64), random.nextInt(4));
                boolean step = o >= 0 && random.nextBoolean();
                for (int field = 0; field < kind.fieldCount(); field++) {
                    float value = step && kind.isPosition(field)
                            ? kind.fromWire(field, old.value(o, field), format) + random.nextInt(-40, 41) / 64f
                            : (float) (kind.isPosition(field) ? random.nextDouble(-50, 50) : random.nextDouble());
                    table.setValue(index, field, kind.toWire(field, value, format));
                }
            }
        }
        return world;
    }

    /** Таблиця одним рядком чисел: slot, generation, tag, поля; і так для кожної сутності. */
    private static String flatten(EntityTable table) {
        int width = 3 + table.kind().fieldCount();
        int[] flat = new int[table.size() * width];
        for (int i = 0; i < table.size(); i++) {
            flat[i * width] = table.slot(i);
            flat[i * width + 1] = table.generation(i);
            flat[i * width + 2] = table.tag(i);
            for (int f = 0; f < table.kind().fieldCount(); f++) {
                flat[i * width + 3 + f] = table.value(i, f);
            }
        }
        return Arrays.toString(flat);
    }
}
