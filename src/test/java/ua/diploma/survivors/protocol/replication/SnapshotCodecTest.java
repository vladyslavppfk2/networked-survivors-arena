package ua.diploma.survivors.protocol.replication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.message.SnapshotMessage;
import ua.diploma.survivors.protocol.message.SnapshotMessage.EnemyState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PickupState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PlayerState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.ProjectileState;
import ua.diploma.survivors.protocol.packet.BitReader;
import ua.diploma.survivors.protocol.packet.BitWriter;

/**
 * Головний інваріант delta compression (DEVELOPMENT_ROADMAP.md, Phase 6):
 * {@code decode(encode(світ, baseline), baseline) == вид, який сервер вважає надісланим}.
 * Перевіряється на сотнях випадкових пар «baseline → новий світ» у всіх форматах.
 */
class SnapshotCodecTest {

    private static final SnapshotFormat[] FORMATS = {
            new SnapshotFormat(false, false), new SnapshotFormat(true, false),
            new SnapshotFormat(false, true), new SnapshotFormat(true, true)};

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void clientReconstructsExactlyWhatServerRecorded(int formatIndex) {
        SnapshotFormat format = FORMATS[formatIndex];
        SplittableRandom random = new SplittableRandom(1000 + formatIndex);
        for (int round = 0; round < 300; round++) {
            WorldView baseline = randomWorld(random, format, null);
            WorldView target = randomWorld(random, format, baseline);
            // Інколи сервер шле все, інколи лише частину змін (бюджет) — інваріант мусить триматися завжди.
            double share = round % 3 == 0 ? 1.0 : random.nextDouble();

            byte[] buffer = new byte[256 * 1024];
            BitWriter w = new BitWriter(buffer, 0, buffer.length);
            SnapshotCodec.writeHeader(w, 500, 400, 7, 0);
            SnapshotCodec.writePlayers(w, format, List.of(), -1);
            SnapshotCodec.writeEvents(w, List.of());
            WorldView recorded = new WorldView();
            for (EntityKind kind : SnapshotCodec.sections(format)) {
                EntityDiff diff = new EntityDiff(kind);
                diff.compute(baseline.table(kind), target.table(kind), target.table(kind), format);
                for (int i = 0; i < diff.size(); i++) {
                    if (random.nextDouble() < share) {
                        diff.select(i);
                    }
                }
                SnapshotCodec.writeSection(w, format, baseline.table(kind), target.table(kind), diff, recorded.table(kind));
            }
            int length = w.flush();

            SnapshotCodec.Decoded decoded = SnapshotCodec.read(new BitReader(buffer, 0, length), format,
                    tick -> tick == 400 ? baseline : null);

            assertThat(decoded.view()).as("round %d", round).isEqualTo(recorded);
            if (share == 1.0) {
                assertThat(decoded.view()).as("everything sent → client has the whole target").isEqualTo(target);
            }
        }
    }

    @Test
    void unchangedWorldCostsAlmostNothingInDelta() {
        SnapshotFormat format = new SnapshotFormat(true, false);
        WorldView world = randomWorld(new SplittableRandom(5), format, null);
        int full = encodedSize(format, WorldView.empty(), world);
        int delta = encodedSize(format, world, world);
        // Лише заголовок і три порожні лічильники секцій.
        assertThat(delta).isLessThan(25);
        assertThat(full).isGreaterThan(20 * delta);
    }

    @Test
    void quantizationRoughlyHalvesFullSnapshot() {
        SplittableRandom random = new SplittableRandom(9);
        WorldView raw = randomWorld(random, SnapshotFormat.RAW, null);
        SnapshotFormat quantized = new SnapshotFormat(true, false);
        int rawSize = encodedSize(SnapshotFormat.RAW, WorldView.empty(), raw);
        WorldView same = WorldView.of(quantized, raw.enemyStates(SnapshotFormat.RAW),
                raw.projectileStates(SnapshotFormat.RAW), raw.pickupStates(SnapshotFormat.RAW));
        int quantizedSize = encodedSize(quantized, WorldView.empty(), same);
        assertThat((double) quantizedSize / rawSize).isBetween(0.3, 0.6);
    }

    @Test
    void ownPlayerIsExactOthersAreQuantized() {
        SnapshotFormat format = new SnapshotFormat(true, false);
        PlayerState me = new PlayerState(1, 2, 10.123456f, -3.3333f, 5.4321f, 0.1f, 100, 7, 120, 0, 3, 4, 15);
        PlayerState other = new PlayerState(2, 3, 10.123456f, -3.3333f, 5.4321f, 0.1f, 100, 7, 120, 0, 3, 4, 15);
        SnapshotMessage snapshot = new SnapshotMessage(10, 0, 1, 0, List.of(me, other), List.of(), List.of(), List.of(),
                List.of());
        byte[] buf = new byte[256];
        BitWriter w = new BitWriter(buf, 0, buf.length);
        SnapshotCodec.writeComplete(w, format, snapshot, 1);
        SnapshotMessage decoded = SnapshotCodec.readComplete(new BitReader(buf, 0, w.flush()), format);

        assertThat(decoded.players().get(0)).isEqualTo(me);
        PlayerState q = decoded.players().get(1);
        assertThat(q.posX()).isNotEqualTo(other.posX()).isCloseTo(other.posX(), within(1 / 128f));
        assertThat(q.velX()).isCloseTo(other.velX(), within(1 / 64f));
    }

    @Test
    void quantizationErrorStaysWithinHalfStep() {
        SplittableRandom random = new SplittableRandom(3);
        for (int i = 0; i < 10_000; i++) {
            float x = (float) (random.nextDouble() * 200 - 100);
            assertThat(Quantization.dequantizePosition(Quantization.quantizePosition(x))).isCloseTo(x, within(1 / 128f + 1e-6f));
            float angle = (float) (random.nextDouble() * 20 - 10);
            float back = Quantization.dequantizeAngle(Quantization.quantizeAngle(angle, 6), 6);
            double diff = Math.abs(Math.IEEEremainder(back - angle, 2 * Math.PI));
            assertThat(diff).isLessThanOrEqualTo(Math.PI / 64 + 1e-6);
        }
        // Значення вже на сітці переживають квантизацію без змін — на цьому тримаються події снарядів.
        assertThat(Quantization.snapPosition(Quantization.snapPosition(7.3f))).isEqualTo(Quantization.snapPosition(7.3f));
    }

    @Test
    void snapshotWithUnknownBaselineIsSkippedNotMisread() {
        SnapshotFormat format = new SnapshotFormat(true, false);
        byte[] buf = new byte[64];
        BitWriter w = new BitWriter(buf, 0, buf.length);
        SnapshotCodec.writeHeader(w, 100, 90, 0, 0);
        SnapshotCodec.writePlayers(w, format, List.of(), -1);
        SnapshotCodec.writeEvents(w, List.of());
        for (EntityKind kind : SnapshotCodec.sections(format)) {
            w.writeUnsigned(0, SnapshotCodec.SECTION_COUNT_BITS);
        }
        int length = w.flush();
        SnapshotDecoder decoder = new SnapshotDecoder(format);

        assertThat(decoder.decode(new BitReader(buf, 0, length))).isNull();
        assertThat(decoder.missingBaseline()).isEqualTo(1);
    }

    @Test
    void updateForEntityMissingInBaselineIsProtocolError() {
        SnapshotFormat format = new SnapshotFormat(true, false);
        byte[] buf = new byte[64];
        BitWriter w = new BitWriter(buf, 0, buf.length);
        w.writeUnsigned(1, SnapshotCodec.SECTION_COUNT_BITS);
        w.writeBits(0, 1);
        w.writeBits(3, 4); // слот 3
        w.writeUnsigned(SnapshotCodec.OP_UPDATE, 2);
        w.writeBits(0, EntityKind.ENEMY.fieldCount());
        int length = w.flush();
        EntityTable result = new EntityTable(EntityKind.ENEMY, 4);

        assertThatThrownBy(() -> SnapshotCodec.readSection(new BitReader(buf, 0, length), format,
                new EntityTable(EntityKind.ENEMY, 4), result))
                .isInstanceOf(ProtocolException.class);
    }

    // ------------------------------------------------------------------------------------

    private static int encodedSize(SnapshotFormat format, WorldView baseline, WorldView target) {
        byte[] buffer = new byte[256 * 1024];
        BitWriter w = new BitWriter(buffer, 0, buffer.length);
        SnapshotCodec.writeHeader(w, 2, 1, 0, 0);
        for (EntityKind kind : SnapshotCodec.sections(format)) {
            EntityDiff diff = new EntityDiff(kind);
            diff.compute(baseline.table(kind), target.table(kind), target.table(kind), format);
            diff.selectAll();
            SnapshotCodec.writeSection(w, format, baseline.table(kind), target.table(kind), diff,
                    new EntityTable(kind, 16));
        }
        return w.flush();
    }

    /**
     * Випадковий світ. Якщо задано {@code previous}, новий світ схожий на нього так, як схожі
     * сусідні снапшоти: більшість сутностей ті самі і трохи зрушили, частина загинула,
     * частина з'явилась (у тому числі в старих слотах з новим поколінням).
     */
    private static WorldView randomWorld(SplittableRandom random, SnapshotFormat format, WorldView previous) {
        List<EnemyState> enemies = new ArrayList<>();
        List<ProjectileState> projectiles = new ArrayList<>();
        List<PickupState> pickups = new ArrayList<>();
        int slots = 400;
        List<EnemyState> oldEnemies = previous == null ? List.of() : previous.enemyStates(format);
        for (int slot = 0; slot < slots; slot++) {
            EnemyState old = find(oldEnemies, slot);
            double roll = random.nextDouble();
            if (old != null && roll < 0.85) {
                boolean moved = random.nextDouble() < 0.7;
                boolean bigJump = random.nextDouble() < 0.05;
                float dx = bigJump ? 5f : moved ? (float) (random.nextDouble() - 0.5) * 0.6f : 0f;
                enemies.add(new EnemyState(slot, old.generation(), old.archetype(), old.posX() + dx, old.posY() - dx,
                        random.nextDouble() < 0.2 ? old.heading() + 0.5f : old.heading(),
                        random.nextDouble() < 0.1 ? old.hpFraction() * 0.5f : old.hpFraction()));
            } else if (roll < (old == null ? 0.3 : 0.9)) {
                int generation = old == null ? random.nextInt(64) : (old.generation() + 1) % 64;
                enemies.add(new EnemyState(slot, generation, random.nextInt(4), randomCoordinate(random),
                        randomCoordinate(random), (float) (random.nextDouble() * 6 - 3), (float) random.nextDouble()));
            }
        }
        for (int slot = 0; slot < 60; slot++) {
            if (random.nextDouble() < 0.4) {
                projectiles.add(new ProjectileState(slot * 3, random.nextInt(64), random.nextInt(2),
                        randomCoordinate(random), randomCoordinate(random), (float) (random.nextDouble() * 6)));
            }
            if (random.nextDouble() < 0.3) {
                pickups.add(new PickupState(slot * 5, random.nextInt(64), 1 + random.nextInt(15),
                        randomCoordinate(random), randomCoordinate(random)));
            }
        }
        return WorldView.of(format, enemies, projectiles, pickups);
    }

    private static float randomCoordinate(SplittableRandom random) {
        return (float) (random.nextDouble() * 100 - 50);
    }

    private static EnemyState find(List<EnemyState> enemies, int slot) {
        for (EnemyState e : enemies) {
            if (e.slot() == slot) {
                return e;
            }
        }
        return null;
    }
}
