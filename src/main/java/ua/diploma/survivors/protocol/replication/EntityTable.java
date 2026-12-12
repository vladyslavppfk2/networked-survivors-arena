package ua.diploma.survivors.protocol.replication;

import java.util.Arrays;

/**
 * Сутності одного виду, як їх бачить клієнт: відсортований за слотом список
 * «слот → покоління, тег, дротові значення полів».
 *
 * <p>Відсортованість — ключова властивість: два види світу (baseline і новий) порівнюються
 * одним проходом «злиттям», як два відсортовані масиви, без хеш-таблиць. І на дроті
 * сутності теж ідуть за зростанням слота — так працює {@code indexDelta}.
 *
 * <p>Дані лежать у паралельних масивах (як і в серверних сховищах), значення полів — одним
 * плоским масивом {@code values[i × fieldCount + field]}.
 */
public final class EntityTable {

    private final EntityKind kind;
    private final int fieldCount;
    private int size;
    private int[] slots;
    private int[] generations;
    private int[] tags;
    private int[] values;

    public EntityTable(EntityKind kind, int initialCapacity) {
        this.kind = kind;
        this.fieldCount = kind.fieldCount();
        int capacity = Math.max(4, initialCapacity);
        this.slots = new int[capacity];
        this.generations = new int[capacity];
        this.tags = new int[capacity];
        this.values = new int[capacity * fieldCount];
    }

    public EntityKind kind() {
        return kind;
    }

    public int size() {
        return size;
    }

    public void clear() {
        size = 0;
    }

    public int slot(int index) {
        return slots[index];
    }

    public int generation(int index) {
        return generations[index];
    }

    public int tag(int index) {
        return tags[index];
    }

    public int value(int index, int field) {
        return values[index * fieldCount + field];
    }

    /** Додає сутність у кінець. Слоти мусять іти строго за зростанням. */
    public void add(int slot, int generation, int tag, int[] source, int sourceOffset) {
        int index = beginAdd(slot, generation, tag);
        System.arraycopy(source, sourceOffset, values, index * fieldCount, fieldCount);
    }

    /** Копіює сутність {@code index} з іншої таблиці того ж виду. */
    public void addFrom(EntityTable other, int index) {
        add(other.slots[index], other.generations[index], other.tags[index], other.values, index * fieldCount);
    }

    /** Додає сутність з поки що нульовими полями; заповнити — через {@link #setValue}. */
    public int beginAdd(int slot, int generation, int tag) {
        if (size > 0 && slot <= slots[size - 1]) {
            throw new IllegalArgumentException("slots must be strictly increasing: " + slots[size - 1] + " -> " + slot);
        }
        ensureCapacity(size + 1);
        slots[size] = slot;
        generations[size] = generation;
        tags[size] = tag;
        Arrays.fill(values, size * fieldCount, (size + 1) * fieldCount, 0);
        return size++;
    }

    public void setValue(int index, int field, int wireValue) {
        values[index * fieldCount + field] = wireValue;
    }

    /** Індекс сутності зі слотом {@code slot} або −1. Двійковий пошук — таблиця відсортована. */
    public int indexOf(int slot) {
        int index = Arrays.binarySearch(slots, 0, size, slot);
        return index >= 0 ? index : -1;
    }

    /** Чи однакові всі поля сутностей {@code index} тут і {@code otherIndex} в іншій таблиці. */
    public boolean sameValues(int index, EntityTable other, int otherIndex) {
        return Arrays.equals(values, index * fieldCount, (index + 1) * fieldCount,
                other.values, otherIndex * fieldCount, (otherIndex + 1) * fieldCount);
    }

    public EntityTable copy() {
        EntityTable copy = new EntityTable(kind, size);
        for (int i = 0; i < size; i++) {
            copy.addFrom(this, i);
        }
        return copy;
    }

    private void ensureCapacity(int needed) {
        if (needed <= slots.length) {
            return;
        }
        int capacity = Math.max(needed, slots.length * 2);
        slots = Arrays.copyOf(slots, capacity);
        generations = Arrays.copyOf(generations, capacity);
        tags = Arrays.copyOf(tags, capacity);
        values = Arrays.copyOf(values, capacity * fieldCount);
    }

    /** Порівняння за вмістом — для тестів «клієнт отримав рівно те, що сервер думає». */
    @Override
    public boolean equals(Object o) {
        if (!(o instanceof EntityTable other) || other.kind != kind || other.size != size) {
            return false;
        }
        return Arrays.equals(slots, 0, size, other.slots, 0, size)
                && Arrays.equals(generations, 0, size, other.generations, 0, size)
                && Arrays.equals(tags, 0, size, other.tags, 0, size)
                && Arrays.equals(values, 0, size * fieldCount, other.values, 0, size * fieldCount);
    }

    @Override
    public int hashCode() {
        return 31 * kind.hashCode() + size;
    }

    @Override
    public String toString() {
        return kind + "[" + size + " entities]";
    }
}
