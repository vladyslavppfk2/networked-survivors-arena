package ua.diploma.survivors.game.sim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.message.InputCommand;

class PlayerMovementTest {

    private static final float DT = 1f / 30;

    @Test
    void fullStickMovesAtFullSpeed() {
        PlayerEntity player = new PlayerEntity(0, 0, 0);
        for (int i = 0; i < 30; i++) {
            PlayerMovement.step(player, new InputCommand(127, 0, 0, 0, 0), DT, GameMap.open(50));
        }
        assertThat(player.posX).isCloseTo(PlayerMovement.SPEED, within(1e-4f));
        assertThat(player.posY).isZero();
    }

    @Test
    void diagonalIsNotFasterThanStraight() {
        PlayerEntity player = new PlayerEntity(0, 0, 0);
        PlayerMovement.step(player, new InputCommand(127, 127, 0, 0, 0), DT, GameMap.open(50));

        float speed = (float) Math.hypot(player.velX, player.velY);
        assertThat(speed).isCloseTo(PlayerMovement.SPEED, within(1e-4f));
    }

    @Test
    void playerCannotLeaveTheArena() {
        PlayerEntity player = new PlayerEntity(0, 49.9f, -49.9f);
        for (int i = 0; i < 10; i++) {
            PlayerMovement.step(player, new InputCommand(127, -127, 0, 0, 0), DT, GameMap.open(50));
        }
        assertThat(player.posX).isEqualTo(50f);
        assertThat(player.posY).isEqualTo(-50f);
    }
}
