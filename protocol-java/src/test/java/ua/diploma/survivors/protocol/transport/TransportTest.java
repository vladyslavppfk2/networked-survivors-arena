package ua.diploma.survivors.protocol.transport;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.message.ReliableMessage;

class TransportTest {

    @Test
    void ackBitsDescribeRecentlyReceivedPackets() {
        ReceivedPacketTracker tracker = new ReceivedPacketTracker();
        for (int seq : new int[]{1, 2, 4, 5}) {
            assertThat(tracker.onReceived(seq)).isTrue();
        }
        assertThat(tracker.ack()).isEqualTo(5);
        // біт0 → 4 (є), біт1 → 3 (нема), біт2 → 2 (є), біт3 → 1 (є)
        assertThat(tracker.ackBits()).isEqualTo(0b1101);
    }

    @Test
    void duplicatesAndLatePacketsAreHandled() {
        ReceivedPacketTracker tracker = new ReceivedPacketTracker();
        tracker.onReceived(10);
        tracker.onReceived(12);

        assertThat(tracker.onReceived(12)).as("duplicate of latest").isFalse();
        assertThat(tracker.onReceived(11)).as("late but new").isTrue();
        assertThat(tracker.onReceived(11)).as("duplicate of late").isFalse();
        assertThat(tracker.ackBits()).isEqualTo(0b11);
    }

    @Test
    void largeJumpAndWrapAroundDoNotBreakTracking() {
        ReceivedPacketTracker tracker = new ReceivedPacketTracker();
        tracker.onReceived(65534);
        tracker.onReceived(65535);
        assertThat(tracker.onReceived(0)).isTrue();
        assertThat(tracker.ack()).isZero();
        assertThat(tracker.ackBits()).isEqualTo(0b11);

        assertThat(tracker.onReceived(100)).isTrue(); // стрибок більший за вікно
        assertThat(tracker.ackBits()).isZero();
        assertThat(tracker.onReceived(50)).as("too old").isFalse();
    }

    @Test
    void sentLogTurnsAcksIntoRttAndCallbacks() {
        SentPacketLog log = new SentPacketLog();
        int first = log.nextSequence();
        int second = log.nextSequence();
        int third = log.nextSequence();
        log.onSent(first, 0);
        log.onSent(second, 0);
        log.onSent(third, 0);

        List<Integer> acked = new ArrayList<>();
        // Інша сторона отримала third і first, але не second.
        log.processAcks(third, 0b10, 50_000_000L, acked::add);
        assertThat(acked).containsExactlyInAnyOrder(first, third);
        assertThat(log.rtt().rttMillis()).isEqualTo(50.0);

        log.processAcks(third, 0b10, 60_000_000L, acked::add);
        assertThat(acked).as("ack is reported once").hasSize(2);

        log.sweepLost(2_000_000_000L);
        assertThat(log.lost()).isEqualTo(1);
    }

    /**
     * Головна перевірка надійного каналу: 500 повідомлень через «мережу», яка губить 30 %
     * пакетів в обидва боки і переставляє їх місцями. Мають дійти всі, по одному разу і по порядку.
     */
    @Test
    void reliableChannelDeliversEverythingInOrderOverLossyLink() {
        Random random = new Random(7);
        ReliableChannel sender = new ReliableChannel();
        ReliableChannel receiver = new ReliableChannel();
        SentPacketLog senderLog = new SentPacketLog();
        ReceivedPacketTracker receiverTracker = new ReceivedPacketTracker();
        List<Integer> delivered = new ArrayList<>();

        int enqueued = 0;
        long now = 0;
        for (int step = 0; step < 5_000 && delivered.size() < 500; step++) {
            // Підкладаємо нові повідомлення поступово: вікно каналу — 256 непідтверджених.
            while (enqueued < 500 && sender.pendingCount() < 200) {
                sender.enqueue(1, new byte[]{(byte) enqueued, (byte) (enqueued >> 8)});
                enqueued++;
            }
            now += 33_000_000L;
            List<ReliableMessage> due = sender.collectDue(now, 66, 1100);
            if (due.isEmpty()) {
                continue;
            }
            int seq = senderLog.nextSequence();
            senderLog.onSent(seq, now);
            sender.onPacketSent(seq, due);

            if (random.nextDouble() < 0.3) {
                continue; // пакет з повідомленнями загубився
            }
            List<ReliableMessage> arrived = new ArrayList<>(due);
            Collections.shuffle(arrived, random); // і всередині пакета порядок не гарантуємо
            receiverTracker.onReceived(seq);
            receiver.receive(arrived, m -> delivered.add((m.data()[0] & 0xFF) | (m.data()[1] & 0xFF) << 8));

            if (random.nextDouble() < 0.3) {
                continue; // загубилась відповідь із підтвердженням
            }
            senderLog.processAcks(receiverTracker.ack(), receiverTracker.ackBits(), now, sender::onPacketAcked);
        }

        List<Integer> expected = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            expected.add(i);
        }
        assertThat(delivered).containsExactlyElementsOf(expected);
    }

    @Test
    void conditionerDropsRoughlyRequestedShare() {
        NetworkConditioner conditioner = new NetworkConditioner(new NetworkConditioner.Settings(0, 0, 20, 0, 3), "t");
        int[] delivered = {0};
        for (int i = 0; i < 10_000; i++) {
            conditioner.process(new byte[1], 0, 1, (d, o, l) -> delivered[0]++);
        }
        assertThat(delivered[0]).isBetween(7_700, 8_300);
        conditioner.close();
    }
}
