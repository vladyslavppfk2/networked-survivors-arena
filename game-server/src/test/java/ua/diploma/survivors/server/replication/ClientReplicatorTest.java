package ua.diploma.survivors.server.replication;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.bits.BitReader;
import ua.diploma.survivors.protocol.bits.BitWriter;
import ua.diploma.survivors.protocol.message.SnapshotFragments;
import ua.diploma.survivors.protocol.message.SnapshotMessage;
import ua.diploma.survivors.protocol.message.SnapshotMessage.EnemyState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PlayerState;
import ua.diploma.survivors.protocol.replication.SnapshotDecoder;
import ua.diploma.survivors.protocol.replication.WorldView;
import ua.diploma.survivors.server.config.ServerConfig.InterestMode;
import ua.diploma.survivors.server.config.ServerConfig.PriorityMode;
import ua.diploma.survivors.server.config.ServerConfig.ProjectileReplication;
import ua.diploma.survivors.server.config.ServerConfig.Replication;
import ua.diploma.survivors.server.config.ServerConfig.ReplicationMode;

/**
 * Сервер і «клієнт» (справжній {@link SnapshotDecoder}) без мережі: снапшоти губляться навмисно,
 * а після кожного отриманого перевіряємо, що клієнт бачить рівно те, що сервер вважає надісланим.
 */
class ClientReplicatorTest {

    private static final int BUDGET = 1180;
    private static final PlayerState ME = new PlayerState(0, 1, 0, 0, 0, 0, 0, 100, 120, 0, 1, 0, 5);

    @Test
    void deltaStaysInBudgetAndClientStaysInSyncDespiteLoss() {
        Replication config = config(ReplicationMode.DELTA, true, InterestMode.OFF, PriorityMode.ACCUMULATOR);
        ClientReplicator replicator = new ClientReplicator(config, 4096, 1024, 2048);
        SnapshotDecoder client = new SnapshotDecoder(replicator.format());
        SplittableRandom random = new SplittableRandom(7);
        Crowd crowd = new Crowd(1000, random);

        int acked = 0;
        int maxBytes = 0;
        for (int tick = 2; tick <= 400; tick += 2) {
            crowd.step(random);
            Sent sent = send(replicator, tick, acked, crowd.view(replicator));
            maxBytes = Math.max(maxBytes, sent.length);
            if (random.nextDouble() < 0.2) {
                continue; // снапшот загубився
            }
            SnapshotMessage received = client.decode(new BitReader(sent.bytes, 0, sent.length));
            assertThat(received).as("baseline is always one the client has").isNotNull();
            assertThat(received.enemies()).as("tick %d", tick).isEqualTo(sent.recorded.enemyStates(replicator.format()));
            acked = tick;
        }
        assertThat(maxBytes).isLessThanOrEqualTo(BUDGET);
    }

    @Test
    void staticWorldConvergesAndThenCostsAlmostNothing() {
        Replication config = config(ReplicationMode.DELTA, true, InterestMode.OFF, PriorityMode.ACCUMULATOR);
        ClientReplicator replicator = new ClientReplicator(config, 4096, 1024, 2048);
        Crowd crowd = new Crowd(1000, new SplittableRandom(1));
        WorldView world = crowd.view(replicator);

        int acked = 0;
        Sent last = null;
        for (int tick = 1; tick <= 40; tick++) {
            last = send(replicator, tick, acked, world);
            acked = tick;
        }
        // 1000 ворогів по ~8 байт не влазять в один снапшот, але за кілька снапшотів доходять усі.
        assertThat(last.recorded).isEqualTo(world);
        // Лишаються тільки заголовок, власний гравець (точні float) і порожні лічильники секцій.
        assertThat(last.length).isLessThan(60);
        assertThat(replicator.lastDeferred()).isZero();
    }

    @Test
    void priorityKeepsNearbyEnemiesFresherThanFarOnes() {
        double[] age = measureAge(config(ReplicationMode.DELTA, true, InterestMode.OFF, PriorityMode.ACCUMULATOR));
        assertThat(age[0]).as("near").isLessThan(age[1] / 2);

        // Без пріоритетів усе вирішує номер слота, а не відстань: оновлюються одні й ті самі
        // перші слоти, а решта «голодує» — і близькі вороги серед них теж.
        double[] naive = measureAge(config(ReplicationMode.DELTA, true, InterestMode.OFF, PriorityMode.OFF));
        assertThat(naive[0]).isGreaterThan(age[0] * 2);
    }

    /**
     * Середній «вік» даних у клієнта — скільки снапшотів тому востаннє прийшло оновлення ворога:
     * [близькі (до 10 м), далекі (понад 30 м)]. Натовп рухається щотіку, а бюджет вміщує
     * оновлення лише для частини, тож хтось завжди чекає.
     */
    private static double[] measureAge(Replication config) {
        ClientReplicator replicator = new ClientReplicator(config, 4096, 1024, 2048);
        SplittableRandom random = new SplittableRandom(11);
        int count = 1500;
        Crowd crowd = new Crowd(count, random);
        EnemyState[] lastSeen = new EnemyState[count];
        int[] updatedAt = new int[count];
        double[] ageSum = new double[2];
        long[] samples = new long[2];
        int acked = 0;
        for (int tick = 1; tick <= 150; tick++) {
            crowd.step(random);
            WorldView world = crowd.view(replicator);
            Sent sent = send(replicator, tick, acked, world);
            acked = tick;
            for (EnemyState seen : sent.recorded.enemyStates(replicator.format())) {
                if (!seen.equals(lastSeen[seen.slot()])) {
                    lastSeen[seen.slot()] = seen;
                    updatedAt[seen.slot()] = tick;
                }
            }
            if (tick < 50) {
                continue; // спершу клієнт має отримати весь натовп
            }
            for (EnemyState truth : world.enemyStates(replicator.format())) {
                double distance = Math.hypot(truth.posX(), truth.posY());
                int group = distance < 10 ? 0 : distance > 30 ? 1 : -1;
                if (group >= 0) {
                    ageSum[group] += tick - updatedAt[truth.slot()];
                    samples[group]++;
                }
            }
        }
        return new double[]{ageSum[0] / samples[0], ageSum[1] / samples[1]};
    }

    @Test
    void interestManagementSendsOnlyNearbyEntitiesWithHysteresis() {
        Replication config = config(ReplicationMode.DELTA, true, InterestMode.GRID, PriorityMode.ACCUMULATOR);
        ClientReplicator replicator = new ClientReplicator(config, 4096, 1024, 2048);

        WorldView first = world(replicator, new EnemyState(0, 1, 0, 20f, 0, 0, 1f), new EnemyState(1, 1, 0, 24f, 0, 0, 1f),
                new EnemyState(2, 1, 0, 40f, 0, 0, 1f));
        Sent sent = send(replicator, 1, 0, first);
        assertThat(slots(sent, replicator)).containsExactly(0);

        // Ворог 0 відійшов на 24 м — це вже поза радіусом входу, але ще в межах виходу: лишається.
        // Ворог 1 так і стоїть на 24 м: його клієнт ніколи не бачив, тож він не з'являється.
        WorldView second = world(replicator, new EnemyState(0, 1, 0, 24f, 0, 0, 1f), new EnemyState(1, 1, 0, 24f, 0, 0, 1f),
                new EnemyState(2, 1, 0, 40f, 0, 0, 1f));
        sent = send(replicator, 2, 1, second);
        assertThat(slots(sent, replicator)).containsExactly(0);

        WorldView third = world(replicator, new EnemyState(0, 1, 0, 27f, 0, 0, 1f), new EnemyState(1, 1, 0, 21f, 0, 0, 1f),
                new EnemyState(2, 1, 0, 40f, 0, 0, 1f));
        sent = send(replicator, 3, 2, third);
        assertThat(slots(sent, replicator)).containsExactly(1);
    }

    @Test
    void fullModeSendsWholeWorldFromEmptyBaseline() {
        Replication config = config(ReplicationMode.FULL, false, InterestMode.OFF, PriorityMode.OFF);
        ClientReplicator replicator = new ClientReplicator(config, 4096, 1024, 2048);
        WorldView world = new Crowd(300, new SplittableRandom(2)).view(replicator);

        send(replicator, 1, 0, world);
        Sent sent = send(replicator, 2, 1, world);

        assertThat(replicator.lastBaselineTick()).isZero();
        assertThat(sent.recorded).isEqualTo(world);
        // ~16 байт на ворога у float32: індекс, op, покоління, архетип, три float і HP.
        assertThat(sent.length).isGreaterThan(300 * 15);
    }

    // ------------------------------------------------------------------------------------

    private record Sent(byte[] bytes, int length, WorldView recorded) {
    }

    private static Sent send(ClientReplicator replicator, int tick, int acked, WorldView world) {
        byte[] buffer = new byte[SnapshotFragments.MAX_SNAPSHOT_SIZE];
        BitWriter w = new BitWriter(buffer, 0, buffer.length);
        WorldView recorded = replicator.write(w, tick, 0, acked, world, List.of(ME), 0, List.of(), 0);
        return new Sent(buffer, w.flush(), recorded);
    }

    private static List<Integer> slots(Sent sent, ClientReplicator replicator) {
        return sent.recorded.enemyStates(replicator.format()).stream().map(EnemyState::slot).toList();
    }

    private static WorldView world(ClientReplicator replicator, EnemyState... enemies) {
        return WorldView.of(replicator.format(), List.of(enemies), List.of(), List.of());
    }

    private static Replication config(ReplicationMode mode, boolean quantization, InterestMode interest,
                                      PriorityMode priority) {
        return new Replication(mode, quantization, interest, priority, BUDGET, ProjectileReplication.STATE, false);
    }

    /** Натовп ворогів навколо гравця в (0, 0), що бродить випадково. */
    private static final class Crowd {
        private final List<EnemyState> enemies = new ArrayList<>();

        Crowd(int count, SplittableRandom random) {
            for (int i = 0; i < count; i++) {
                enemies.add(new EnemyState(i, 1, random.nextInt(4), (float) (random.nextDouble() * 100 - 50),
                        (float) (random.nextDouble() * 100 - 50), 0f, 1f));
            }
        }

        void step(SplittableRandom random) {
            for (int i = 0; i < enemies.size(); i++) {
                EnemyState e = enemies.get(i);
                enemies.set(i, new EnemyState(e.slot(), e.generation(), e.archetype(),
                        e.posX() + (float) (random.nextDouble() - 0.5) * 0.4f,
                        e.posY() + (float) (random.nextDouble() - 0.5) * 0.4f, e.heading(), e.hpFraction()));
            }
        }

        WorldView view(ClientReplicator replicator) {
            return WorldView.of(replicator.format(), enemies, List.of(), List.of());
        }
    }
}
