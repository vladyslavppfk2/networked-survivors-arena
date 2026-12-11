package ua.diploma.survivors.server.sim.enemy;

/**
 * Типи ворогів. Код ({@link #id}) іде в снапшот (4 біти) — клієнт за ним вибирає спрайт.
 *
 * <p>Числа підібрані відносно гравця (6 м/с): від усіх, крім рою, можна втекти, але кожен тип
 * тисне по-своєму — бігуни змушують рухатися, громили — витрачати багато пострілів,
 * рій — стріляти по площі (NOVA, AURA).
 */
public enum EnemyArchetype {

    /** Повільний і живучий — основна маса натовпу. */
    GRUNT(0, 2.6f, 30f, 0.45f, 10, 1),
    /** Швидкий і крихкий. З'являється з 2-ї хвилі. */
    RUNNER(1, 4.2f, 14f, 0.35f, 6, 1),
    /** Великий, повільний, дуже живучий. З'являється з 4-ї хвилі, дає багато досвіду. */
    BRUTE(2, 1.8f, 140f, 0.7f, 20, 5),
    /** Дрібнота, що приходить зграями по п'ять. З'являється з 3-ї хвилі. */
    SWARMER(3, 5.0f, 6f, 0.25f, 4, 1);

    /** Найбільший радіус серед усіх типів: з таким запасом шукаємо сусідів у сітці. */
    public static final float MAX_RADIUS = 0.7f;

    private static final EnemyArchetype[] BY_ID = values();

    public final int id;
    /** м/с */
    public final float speed;
    /** HP на першій хвилі; далі множиться на коефіцієнт хвилі. */
    public final float baseHp;
    /** м */
    public final float radius;
    /** Скільки HP знімає гравцю дотиком. */
    public final int contactDamage;
    /** Цінність кристала, що випаде після смерті (1..15 — 4 біти в снапшоті). */
    public final int experience;

    EnemyArchetype(int id, float speed, float baseHp, float radius, int contactDamage, int experience) {
        this.id = id;
        this.speed = speed;
        this.baseHp = baseHp;
        this.radius = radius;
        this.contactDamage = contactDamage;
        this.experience = experience;
    }

    public static EnemyArchetype byId(int id) {
        return BY_ID[id];
    }
}
