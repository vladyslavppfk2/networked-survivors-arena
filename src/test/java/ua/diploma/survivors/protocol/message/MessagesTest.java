package ua.diploma.survivors.protocol.message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.PacketType;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.message.GameplayMessages.FinalStatus;
import ua.diploma.survivors.protocol.message.GameplayMessages.LevelUpOffer;
import ua.diploma.survivors.protocol.message.GameplayMessages.MatchEnd;
import ua.diploma.survivors.protocol.message.GameplayMessages.Outcome;
import ua.diploma.survivors.protocol.message.GameplayMessages.PlayerResult;
import ua.diploma.survivors.protocol.message.GameplayMessages.UpgradeApplied;
import ua.diploma.survivors.protocol.message.GameplayMessages.UpgradeChoice;
import ua.diploma.survivors.protocol.message.GameplayMessages.WaveStarted;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ChallengeResponse;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ConnectAccept;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ConnectRequest;
import ua.diploma.survivors.protocol.Gear;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.Loadout;
import ua.diploma.survivors.protocol.message.LifecycleMessages.PlayerJoined;
import ua.diploma.survivors.protocol.message.SnapshotMessage.EnemyState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PickupState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PlayerState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.ProjectileState;
import ua.diploma.survivors.protocol.packet.BitReader;
import ua.diploma.survivors.protocol.packet.BitWriter;
import ua.diploma.survivors.protocol.packet.IndexDelta;
import ua.diploma.survivors.protocol.packet.PacketBuilder;
import ua.diploma.survivors.protocol.packet.PacketReader;
import ua.diploma.survivors.protocol.replication.SnapshotCodec;
import ua.diploma.survivors.protocol.replication.SnapshotFormat;

class MessagesTest {

    @Test
    void inputRoundTrip() {
        InputMessage input = new InputMessage(120, 116, 41, List.of(
                new InputCommand(127, 0, 1024, InputCommand.FIRE, 1),
                new InputCommand(-128, -127, 4095, 0, 63)));

        byte[] buf = new byte[64];
        BitWriter w = new BitWriter(buf, 0, buf.length);
        input.write(w);
        int bytes = w.flush();

        // 32*3 + 3 + 2 * (8+8+12+4+6) = 175 біт → 22 байти: ось навіщо бітове пакування
        assertThat(bytes).isEqualTo(22);
        assertThat(InputMessage.read(new BitReader(buf, 0, bytes))).isEqualTo(input);
        assertThat(input.lastCommandSeq()).isEqualTo(42);
    }

    @Test
    void smallSnapshotFitsIntoOnePacketAndSurvivesRoundTrip() {
        SnapshotMessage snapshot = new SnapshotMessage(900, 0, 77, 65530,
                List.of(new PlayerState(0, 1, -12.5f, 3.25f, 6f, 0f, 100, 77, 120, PlayerState.STATE_ALIVE, 1, 0, 5),
                        new PlayerState(3, 4, 49.99f, -50f, 0f, -6f, 4095, 1023, 1023, PlayerState.STATE_DOWNED,
                                63, 65535, 65535)),
                List.of(new EnemyState(0, 1, 0, 1f, 2f, 0.5f, 1f),
                        new EnemyState(3, 63, 1, -7f, 8f, -3f, 0f),
                        new EnemyState(300, 5, 0, 0f, 0f, 0f, 1f),
                        new EnemyState(40_000, 0, 1, 10f, 10f, 1f, 1f)),
                List.of(new ProjectileState(2, 7, 0, 5f, 5f, 1.25f)),
                List.of(new PickupState(0, 0, 1, -3f, 4f), new PickupState(17, 9, 15, 7.5f, -2f)),
                List.of(new GameEvent.Hit(false, 3, 20, true),
                        new GameEvent.EnemyKilled(3, 2),
                        new GameEvent.PlayerDowned(3),
                        new GameEvent.PlayerRevived(1),
                        new GameEvent.PlayerDied(2),
                        // Довжину беремо кратною кроку кодування (5 см), щоб порівнювати точно.
                        new GameEvent.Hitscan(1, 2048, 240 * GameEvent.HITSCAN_LENGTH_STEP),
                        // Точка старту снаряда — на сітці 1/64 м, як її ставить сервер.
                        new GameEvent.MeleeSwing(3, 4095),
                        new GameEvent.ProjectileSpawned(513, 63, 1, 12.5f, -3.015625f, 4095, 123_456, 3),
                        new GameEvent.ProjectileDespawned(513, GameEvent.ProjectileDespawned.OUT_OF_ARENA)));

        PacketBuilder builder = new PacketBuilder();
        builder.begin(PacketType.SNAPSHOT);
        BitWriter w = builder.bits();
        SnapshotCodec.writeComplete(w, SnapshotFormat.RAW, snapshot, -1);
        builder.endBits(w);
        int length = builder.seal();

        byte[] packet = Arrays.copyOf(builder.array(), length);
        assertThat(SnapshotCodec.readComplete(PacketReader.payloadBits(packet, length), SnapshotFormat.RAW)).isEqualTo(snapshot);
    }

    @Test
    void enemyHealthIsTransmittedWithSixteenBitPrecision() {
        SnapshotMessage snapshot = new SnapshotMessage(1, 0, 0, 0, List.of(),
                List.of(new EnemyState(0, 0, 0, 0f, 0f, 0f, 1f / 3)), List.of(), List.of(), List.of());
        byte[] buf = new byte[64];
        BitWriter w = new BitWriter(buf, 0, buf.length);
        SnapshotCodec.writeComplete(w, SnapshotFormat.RAW, snapshot, -1);
        int bytes = w.flush();

        float decoded = SnapshotCodec.readComplete(new BitReader(buf, 0, bytes), SnapshotFormat.RAW).enemies().get(0).hpFraction();
        assertThat(decoded).isCloseTo(1f / 3, within(1e-4f));
    }

    @Test
    void indexDeltaUsesShortCodesForDenseSlots() {
        byte[] buf = new byte[64];
        BitWriter w = new BitWriter(buf, 0, buf.length);
        int[] indices = {0, 1, 15, 16, 31, 300, 65535};
        int previous = IndexDelta.START;
        for (int index : indices) {
            IndexDelta.write(w, previous, index);
            previous = index;
        }
        int bytes = w.flush();

        // 0,1 → пропуски 0,0 (по 5 біт); 15 → 13 (5); 16 → 0 (5); 31 → 14 (5); 300 → 268 (18); 65535 → 18
        assertThat(bytes).isEqualTo((5 * 5 + 18 + 18 + 7) / 8);
        BitReader r = new BitReader(buf, 0, bytes);
        previous = IndexDelta.START;
        for (int index : indices) {
            previous = IndexDelta.read(r, previous);
            assertThat(previous).isEqualTo(index);
        }
    }

    @Test
    void bigSnapshotIsSplitIntoFragmentsAndReassembledDespiteReorderingAndDuplicates() {
        List<EnemyState> enemies = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            enemies.add(new EnemyState(i, i % 64, i % 2, i * 0.1f, -i * 0.1f, i, 1f));
        }
        SnapshotMessage snapshot = new SnapshotMessage(42, 0, 7, 0, List.of(), enemies, List.of(), List.of(), List.of());
        byte[] encoded = new byte[SnapshotFragments.MAX_SNAPSHOT_SIZE];
        BitWriter w = new BitWriter(encoded, 0, encoded.length);
        SnapshotCodec.writeComplete(w, SnapshotFormat.RAW, snapshot, -1);
        int length = w.flush();
        int count = SnapshotFragments.fragmentCount(length);
        assertThat(count).isGreaterThan(1);

        List<ByteBuffer> fragments = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ByteBuffer buf = ByteBuffer.allocate(ProtocolConstants.MAX_PAYLOAD_SIZE).order(ByteOrder.LITTLE_ENDIAN);
            SnapshotFragments.writeFragment(buf, 42, encoded, length, i);
            assertThat(buf.position()).isLessThanOrEqualTo(ProtocolConstants.MAX_PAYLOAD_SIZE);
            fragments.add(buf.flip());
        }
        Collections.reverse(fragments);
        fragments.add(1, fragments.get(0).duplicate().order(ByteOrder.LITTLE_ENDIAN)); // дублікат

        SnapshotFragments.Assembler assembler = new SnapshotFragments.Assembler();
        int assembled = -1;
        for (ByteBuffer fragment : fragments) {
            int result = assembler.accept(fragment);
            if (result >= 0) {
                assembled = result;
            }
        }
        assertThat(assembled).isEqualTo(length);
        assertThat(SnapshotCodec.readComplete(new BitReader(assembler.buffer(), 0, assembled), SnapshotFormat.RAW)).isEqualTo(snapshot);
    }

    @Test
    void incompleteOlderSnapshotIsDroppedWhenNewerOneStarts() {
        byte[] data = new byte[SnapshotFragments.FRAGMENT_DATA_SIZE * 2];
        SnapshotFragments.Assembler assembler = new SnapshotFragments.Assembler();

        assertThat(assembler.accept(fragment(10, data, 0))).isEqualTo(-1);
        assertThat(assembler.accept(fragment(12, data, 0))).isEqualTo(-1); // почався новіший
        assertThat(assembler.accept(fragment(10, data, 1))).as("old snapshot is gone").isEqualTo(-1);
        assertThat(assembler.accept(fragment(12, data, 1))).isEqualTo(data.length);
    }

    private static ByteBuffer fragment(int tick, byte[] data, int index) {
        ByteBuffer buf = ByteBuffer.allocate(ProtocolConstants.MAX_PAYLOAD_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        SnapshotFragments.writeFragment(buf, tick, data, data.length, index);
        return buf.flip();
    }

    @Test
    void connectRequestIsPaddedSoTheReplyIsAlwaysSmaller() {
        PacketBuilder builder = new PacketBuilder();
        new ConnectRequest(new byte[200]).write(builder.begin(PacketType.CONNECT_REQUEST));
        int length = builder.seal();

        assertThat(length).isEqualTo(ProtocolConstants.CONNECT_REQUEST_PADDED_SIZE);
        byte[] packet = Arrays.copyOf(builder.array(), length);
        assertThat(ConnectRequest.read(PacketReader.payload(packet, length)).token()).hasSize(200);
    }

    @Test
    void challengeResponseAndAcceptRoundTrip() {
        ByteBuffer buf = ByteBuffer.allocate(1200).order(ByteOrder.LITTLE_ENDIAN);
        byte[] cookie = new byte[HandshakeMessages.COOKIE_SIZE];
        Arrays.fill(cookie, (byte) 7);
        new ChallengeResponse(cookie, new byte[]{1, 2, 3}).write(buf);
        ConnectAccept accept = new ConnectAccept(-5, 2, 3, 30, 2, 12345, 0b101, 50f, 0xDEADBEEF, "dungeon");
        accept.write(buf);
        buf.flip();

        ChallengeResponse response = ChallengeResponse.read(buf);
        assertThat(response.cookie()).isEqualTo(cookie);
        assertThat(response.token()).containsExactly(1, 2, 3);
        assertThat(ConnectAccept.read(buf)).isEqualTo(accept);
    }

    @Test
    void truncatedPayloadIsProtocolError() {
        ByteBuffer buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 100).flip(); // обіцяємо токен на 100 байт, а даних немає
        assertThatThrownBy(() -> ConnectRequest.read(buf)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void reliablePacketRoundTrip() {
        List<ReliableMessage> messages = List.of(
                new ReliableMessage(65535, ReliableMessageType.PLAYER_JOINED, new PlayerJoined(2, new Loadout(Hero.DWARF, Gear.HATCHETS, null), 5.6f, 0.4f, 11f, 0f, "Олена").encode()),
                new ReliableMessage(0, ReliableMessageType.CLIENT_READY, new byte[0]));
        ByteBuffer buf = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        ReliableMessage.writePacket(buf, messages);
        buf.flip();

        List<ReliableMessage> read = ReliableMessage.readPacket(buf);
        assertThat(read).hasSize(2);
        assertThat(read.get(0).id()).isEqualTo(65535);
        assertThat(PlayerJoined.decode(read.get(0).data())).isEqualTo(new PlayerJoined(2, new Loadout(Hero.DWARF, Gear.HATCHETS, null), 5.6f, 0.4f, 11f, 0f, "Олена"));
        assertThat(read.get(1).type()).isEqualTo(ReliableMessageType.CLIENT_READY);
    }

    @Test
    void gameplayMessagesSurviveRoundTrip() {
        assertThat(WaveStarted.decode(new WaveStarted(7, 12_345).encode())).isEqualTo(new WaveStarted(7, 12_345));
        LevelUpOffer offer = new LevelUpOffer(65535, List.of(1, 17, 32));
        assertThat(LevelUpOffer.decode(offer.encode())).isEqualTo(offer);
        assertThat(UpgradeApplied.decode(new UpgradeApplied(3, 4, 5).encode())).isEqualTo(new UpgradeApplied(3, 4, 5));
        assertThat(UpgradeChoice.decode(new UpgradeChoice(42, 2).encode())).isEqualTo(new UpgradeChoice(42, 2));

        MatchEnd end = new MatchEnd(Outcome.VICTORY, 10, 600_000, 1500, 1620, 310, List.of(
                new PlayerResult(0, 700, 12_345_678_901L, 450, 900, 24, 600_000, FinalStatus.SURVIVED),
                new PlayerResult(2, 3, 40, 100, 5, 2, 31_000, FinalStatus.DISCONNECTED)));
        assertThat(MatchEnd.decode(end.encode())).isEqualTo(end);
    }

    @Test
    void truncatedMatchEndIsProtocolError() {
        byte[] full = new MatchEnd(Outcome.DEFEAT, 1, 1, 0, 0, 0,
                List.of(new PlayerResult(0, 0, 0, 0, 0, 1, 0, FinalStatus.DIED))).encode();
        assertThatThrownBy(() -> MatchEnd.decode(Arrays.copyOf(full, full.length - 1)))
                .isInstanceOf(ProtocolException.class);
    }

    @Test
    void chestMessagesRoundTrip() {
        GameplayMessages.Chests chests = new GameplayMessages.Chests(0x8000_0021);
        assertThat(GameplayMessages.Chests.decode(chests.encode())).isEqualTo(chests);

        GameplayMessages.ChestOpened opened =
                new GameplayMessages.ChestOpened(27, 3, 70, GameplayMessages.ChestBonus.FURY);
        assertThat(GameplayMessages.ChestOpened.decode(opened.encode())).isEqualTo(opened);
    }
}
