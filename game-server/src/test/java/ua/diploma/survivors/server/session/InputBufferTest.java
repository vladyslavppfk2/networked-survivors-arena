package ua.diploma.survivors.server.session;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.message.InputCommand;

class InputBufferTest {

    private static InputCommand move(int x) {
        return new InputCommand(x, 0, 0, InputCommand.FIRE, 0);
    }

    @Test
    void commandsAreExecutedOnePerTickInOrder() {
        InputBuffer buffer = new InputBuffer();
        buffer.add(2, move(20));
        buffer.add(1, move(10)); // прийшли не по порядку
        buffer.add(3, move(30));

        assertThat(buffer.next().moveX()).isEqualTo(10);
        assertThat(buffer.next().moveX()).isEqualTo(20);
        assertThat(buffer.next().moveX()).isEqualTo(30);
        assertThat(buffer.lastProcessed()).isEqualTo(3);
    }

    @Test
    void missingCommandRepeatsMovementButNotButtons() {
        InputBuffer buffer = new InputBuffer();
        buffer.add(1, move(50));
        buffer.next();

        InputCommand filler = buffer.next(); // №2 ще не прийшла
        assertThat(filler.moveX()).isEqualTo(50);
        assertThat(filler.pressed(InputCommand.FIRE)).isFalse();
        assertThat(buffer.lastProcessed()).isEqualTo(1);

        buffer.add(2, move(60)); // запізніла команда все одно виконується
        assertThat(buffer.next().moveX()).isEqualTo(60);
    }

    @Test
    void duplicatesAndAlreadyExecutedCommandsAreIgnored() {
        InputBuffer buffer = new InputBuffer();
        buffer.add(1, move(1));
        buffer.next();
        buffer.add(1, move(99));

        assertThat(buffer.next().moveX()).as("repeats #1, not the duplicate").isEqualTo(1);
    }

    @Test
    void backlogIsBoundedSoLatencyDoesNotGrow() {
        InputBuffer buffer = new InputBuffer();
        for (int seq = 1; seq <= 20; seq++) {
            buffer.add(seq, move(seq));
        }
        InputCommand first = buffer.next();

        assertThat(first.moveX()).isEqualTo(20 - InputBuffer.MAX_BACKLOG + 1);
        assertThat(buffer.skippedCommands()).isEqualTo(20 - InputBuffer.MAX_BACKLOG);
    }
}
