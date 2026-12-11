package ua.diploma.survivors.server.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.message.GameEvent;

class EventQueueTest {

    private final EventQueue queue = new EventQueue();

    @Test
    void eventsAreRepeatedUntilSnapshotWithThemIsAcknowledged() {
        queue.push(new GameEvent.PlayerDowned(0));
        queue.push(new GameEvent.PlayerDowned(1));

        List<GameEvent> first = new ArrayList<>();
        assertThat(queue.collect(10, first, 64)).isZero();
        assertThat(first).hasSize(2);

        queue.push(new GameEvent.PlayerRevived(0));
        // Снапшот 10 загубився: клієнт ще підтверджує лише 8.
        queue.acknowledge(8);
        List<GameEvent> second = new ArrayList<>();
        assertThat(queue.collect(12, second, 64)).isZero();
        assertThat(second).hasSize(3);

        // Дійшов снапшот 10 — перші дві події доставлені, третя (вперше в 12) ще ні.
        queue.acknowledge(10);
        List<GameEvent> third = new ArrayList<>();
        assertThat(queue.collect(14, third, 64)).isEqualTo(2);
        assertThat(third).containsExactly(new GameEvent.PlayerRevived(0));
    }

    @Test
    void eventsBeyondPerSnapshotLimitAreNotAcknowledgedPrematurely() {
        for (int i = 0; i < 5; i++) {
            queue.push(new GameEvent.PlayerDowned(i % 4));
        }
        queue.collect(10, new ArrayList<>(), 3);
        queue.acknowledge(10);

        // Події 3 і 4 у снапшот 10 не влізли — вони мають лишитися в черзі.
        assertThat(queue.size()).isEqualTo(2);
        List<GameEvent> rest = new ArrayList<>();
        assertThat(queue.collect(12, rest, 3)).isEqualTo(3);
        assertThat(rest).hasSize(2);
    }

    @Test
    void overflowDropsOldestEvents() {
        for (int i = 0; i < EventQueue.CAPACITY + 10; i++) {
            queue.push(new GameEvent.PlayerDowned(0));
        }
        assertThat(queue.size()).isEqualTo(EventQueue.CAPACITY);
        assertThat(queue.dropped()).isEqualTo(10);
        assertThat(queue.collect(1, new ArrayList<>(), 1)).isEqualTo(10);
    }
}
