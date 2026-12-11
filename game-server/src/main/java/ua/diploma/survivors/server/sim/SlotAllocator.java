package ua.diploma.survivors.server.sim;

/**
 * Видає вільні слоти в SoA-сховищі (GAME_SERVER.md §4) і стежить за їхніми поколіннями.
 *
 * <p>Індекс слота — це id сутності на дроті. Якщо одразу віддати слот загиблого ворога новому,
 * клієнт, який ще не бачив смерті (снапшот загубився), вирішить, що старий ворог «телепортувався».
 * Тому:
 * <ul>
 *   <li>звільнений слот повертається в обіг не раніше ніж через {@code reuseDelayTicks};</li>
 *   <li>кожне звільнення збільшує {@code generation} слота (6 біт, по колу) — клієнт бачить,
 *       що в слоті вже інша сутність.</li>
 * </ul>
 * Звільнені слоти стоять у черзі FIFO: найдавніше звільнений першим і повертається.
 * Нові (ще не використані) слоти видаються лише тоді, коли в черзі немає «дозрілих» —
 * так зайняті індекси лишаються щільними, і різниці індексів у снапшоті коротші.
 */
public final class SlotAllocator {

    public static final int GENERATION_MASK = 0x3F;

    private final int capacity;
    private final int reuseDelayTicks;
    private final int[] generation;
    private final int[] freedSlots;
    private final int[] freedAtTick;
    private int queueHead;
    private int queueSize;
    private int highWater;
    private int used;

    public SlotAllocator(int capacity, int reuseDelayTicks) {
        this.capacity = capacity;
        this.reuseDelayTicks = reuseDelayTicks;
        this.generation = new int[capacity];
        this.freedSlots = new int[capacity];
        this.freedAtTick = new int[capacity];
    }

    /** @return індекс слота або −1, якщо все зайнято (чи ще «остигає» після звільнення). */
    public int allocate(int tick) {
        int slot;
        if (queueSize > 0 && tick - freedAtTick[queueHead] >= reuseDelayTicks) {
            slot = freedSlots[queueHead];
            queueHead = (queueHead + 1) % capacity;
            queueSize--;
        } else if (highWater < capacity) {
            slot = highWater++;
        } else {
            return -1;
        }
        used++;
        return slot;
    }

    public void free(int slot, int tick) {
        generation[slot] = (generation[slot] + 1) & GENERATION_MASK;
        int tail = (queueHead + queueSize) % capacity;
        freedSlots[tail] = slot;
        freedAtTick[tail] = tick;
        queueSize++;
        used--;
    }

    public int generation(int slot) {
        return generation[slot];
    }

    /** Усі коли-небудь видані слоти лежать у [0, highWater) — далі перебирати немає сенсу. */
    public int highWater() {
        return highWater;
    }

    public int used() {
        return used;
    }

    public int capacity() {
        return capacity;
    }
}
