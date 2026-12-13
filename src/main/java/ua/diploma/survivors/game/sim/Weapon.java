package ua.diploma.survivors.game.sim;

/**
 * Зброя гравця. Чотири різні механіки — кожна по-своєму навантажує мережу,
 * і це навмисно (EXPERIMENTS.md):
 * <ul>
 *   <li>{@link #BOLT} — керований снаряд: стріляє, поки затиснуто FIRE, туди, куди цілиться гравець;</li>
 *   <li>{@link #LASER} — hitscan: влучає миттєво. Саме на ньому перевірятиметься lag compensation
 *       (Phase 6), бо для миттєвого пострілу важливо, де ворог був <i>на екрані</i> гравця;</li>
 *   <li>{@link #NOVA} — сама б'є кільцем снарядів навколо гравця: багато снарядів = багато трафіку
 *       в режимі {@code projectiles: state};</li>
 *   <li>{@link #AURA} — сама б'є всіх поруч: снарядів немає, зате багато подій HIT.</li>
 * </ul>
 * Рівень зброї (1..{@link #MAX_LEVEL}) підвищує шкоду на 25 % за рівень; NOVA додатково отримує
 * більше снарядів, AURA — більший радіус.
 */
public enum Weapon {

    //    kind               proj  cooldown speed  damage reach radius  crit
    BOLT(Kind.AIMED_PROJECTILE, 0, 0.30f, 18f, 10f, 21.6f, 0.15f, 0.10f),
    LASER(Kind.HITSCAN, -1, 0.50f, 0f, 22f, 12f, 0f, 0.15f),
    NOVA(Kind.NOVA, 1, 2.00f, 10f, 8f, 9f, 0.20f, 0.05f),
    AURA(Kind.AURA, -1, 0.50f, 0f, 4f, 2f, 0f, 0f),
    /** Змах дугою: б'є всіх перед гравцем і відкидає їх. */
    SWORD(Kind.MELEE, -1, 0.50f, 0f, 12f, 2.8f, 0f, 0.10f),
    /** Важка сокира: летить недалеко, зате крізь кількох ворогів. */
    AXE(Kind.AIMED_PROJECTILE, 2, 0.80f, 13f, 18f, 9f, 0.30f, 0.10f);

    public enum Kind { AIMED_PROJECTILE, HITSCAN, MELEE, NOVA, AURA }

    /** Половина кута дуги меча: 65° в обидва боки від прицілу. */
    public static final float MELEE_HALF_ARC = (float) Math.toRadians(65);
    /** На скільки метрів меч відкидає звичайного ворога; великих — пропорційно менше. */
    public static final float MELEE_KNOCKBACK = 1.6f;

    public static final int MAX_LEVEL = 5;
    public static final float CRIT_MULTIPLIER = 2f;

    public final Kind kind;
    /** Код архетипу снаряда в снапшоті (−1 — снарядів немає). */
    public final int projectileArchetype;
    public final float cooldownSeconds;
    /** м/с */
    public final float projectileSpeed;
    public final float damage;
    /** Дальність: шлях снаряда до зникнення, довжина променя лазера або радіус аури, м. */
    public final float reach;
    public final float projectileRadius;
    public final float critChance;

    Weapon(Kind kind, int projectileArchetype, float cooldownSeconds, float projectileSpeed, float damage,
           float reach, float projectileRadius, float critChance) {
        this.kind = kind;
        this.projectileArchetype = projectileArchetype;
        this.cooldownSeconds = cooldownSeconds;
        this.projectileSpeed = projectileSpeed;
        this.damage = damage;
        this.reach = reach;
        this.projectileRadius = projectileRadius;
        this.critChance = critChance;
    }

    /**
     * Основна зброя б'є лише за кнопкою FIRE і належить одному герою ({@link HeroStats}).
     * Додаткова спрацьовує сама, щойно перезарядилась, і доступна всім через апгрейди.
     */
    public boolean manual() {
        return kind == Kind.AIMED_PROJECTILE || kind == Kind.HITSCAN || kind == Kind.MELEE;
    }

    /** Скількох ворогів снаряд може зачепити, перш ніж зникне. */
    public int pierce(int level) {
        return this == AXE ? 2 + level : 1;
    }

    public float damageAt(int level, float might) {
        return damage * (1 + 0.25f * (level - 1)) * might;
    }

    public int novaCount(int level) {
        return 8 + 2 * (level - 1);
    }

    public float auraRadius(int level) {
        return reach + 0.3f * (level - 1);
    }

    public static Weapon byProjectileArchetype(int archetype) {
        for (Weapon weapon : values()) {
            if (weapon.projectileArchetype == archetype) {
                return weapon;
            }
        }
        throw new IllegalArgumentException("unknown projectile archetype " + archetype);
    }
}
