package ua.diploma.survivors.server.session;

import ua.diploma.survivors.protocol.message.InputCommand;

/**
 * Черга команд одного гравця. Сервер виконує рівно одну команду на тік.
 *
 * <p>Навіщо буфер, а не «остання отримана команда»: пакети приходять нерівно (джитер),
 * інколи по два за тік, інколи жодного. Буфер згладжує це — команди лягають за номерами,
 * а виконуються рівномірно, по одній.
 *
 * <p>Що робимо, коли команди на цей тік немає (пакет загубився, а надлишковість не врятувала):
 * повторюємо попередній рух, але без натиснутих кнопок — гравець продовжує йти туди, куди йшов,
 * але сервер не «вигадує» постріл. Номер обробленої команди при цьому не просуваємо,
 * тож коли запізніла команда таки прийде, вона буде виконана.
 *
 * <p>Щоб через такі паузи затримка не накопичувалась, черга не може бути довшою за
 * {@link #MAX_BACKLOG}: якщо клієнт «втік уперед», найстаріші команди пропускаємо.
 * Повноцінна синхронізація годинника клієнта з сервером з'явиться у Phase 4
 * (NETWORK_SYNCHRONIZATION.md §1), тоді цей запобіжник спрацьовуватиме рідко.
 *
 * <p>Номери команд — звичайні int від 1. На 30 командах/с переповнення настане через 2 роки гри.
 */
public final class InputBuffer {

    private static final int CAPACITY = 64;
    static final int MAX_BACKLOG = 6;

    private final InputCommand[] commands = new InputCommand[CAPACITY];
    private final int[] sequences = new int[CAPACITY];
    /** Який тік світу бачив гравець, коли створював команду, — для lag compensation. */
    private final int[] viewTicks = new int[CAPACITY];
    private int currentViewTick;
    private int lastProcessed;
    private int newestReceived;
    private InputCommand current = InputCommand.IDLE;
    private long missedTicks;
    private long skippedCommands;

    public InputBuffer() {
        java.util.Arrays.fill(sequences, -1);
    }

    public void add(int sequence, InputCommand command) {
        add(sequence, command, 0);
    }

    public void add(int sequence, InputCommand command, int viewTick) {
        // Уже виконані й підозріло далекі (клієнт бреше або збився) — ігноруємо.
        if (sequence <= lastProcessed || sequence > lastProcessed + CAPACITY) {
            return;
        }
        int slot = sequence % CAPACITY;
        sequences[slot] = sequence;
        commands[slot] = command;
        viewTicks[slot] = viewTick;
        newestReceived = Math.max(newestReceived, sequence);
    }

    /** Команда для поточного тіку. */
    public InputCommand next() {
        if (newestReceived - lastProcessed > MAX_BACKLOG) {
            int skipTo = newestReceived - MAX_BACKLOG;
            skippedCommands += skipTo - lastProcessed;
            lastProcessed = skipTo;
        }
        int wanted = lastProcessed + 1;
        int slot = wanted % CAPACITY;
        if (sequences[slot] == wanted) {
            lastProcessed = wanted;
            current = commands[slot];
            currentViewTick = viewTicks[slot];
            return current;
        }
        if (newestReceived > 0) {
            missedTicks++;
        }
        return current.withoutButtons();
    }

    /** Тік огляду для команди, яку щойно повернув {@link #next()}. */
    public int currentViewTick() {
        return currentViewTick;
    }

    /** Номер останньої виконаної команди — іде клієнту в снапшоті для reconciliation. */
    public int lastProcessed() {
        return lastProcessed;
    }

    public int backlog() {
        return Math.max(0, newestReceived - lastProcessed);
    }

    public long missedTicks() {
        return missedTicks;
    }

    public long skippedCommands() {
        return skippedCommands;
    }
}
