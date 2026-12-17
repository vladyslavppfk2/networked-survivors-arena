package ua.diploma.survivors.game.sim;

import ua.diploma.survivors.protocol.Gear;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.Loadout;
import ua.diploma.survivors.protocol.Talents;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PlayerState;

/**
 * Ігровий стан одного персонажа на сервері — це і є «джерело істини».
 *
 * <p>Гравців максимум четверо, тому тут звичайний об'єкт з полями. Для сотень ворогів
 * використано інший підхід — масиви полів (ADR-005), там це вже питання швидкодії.
 *
 * <p>Похідні характеристики (максимальне HP, швидкість, множник шкоди…) не зберігаються,
 * а щоразу рахуються з рівнів апгрейдів. Так неможливо, щоб вони «розійшлися» з тим,
 * що гравець насправді взяв, — і клієнт може порахувати їх тими самими формулами.
 */
public final class PlayerEntity {

    /** Радіус «тіла» для контакту з ворогами, м. */
    public static final float RADIUS = 0.4f;
    public static final float BASE_PICKUP_RADIUS = 1.0f;

    // Що дають амулети. Магазин показує ці самі числа (GearVectors).
    public static final float GUARDIAN_HP_BONUS = 0.15f;
    public static final float WIND_SPEED_BONUS = 0.05f;
    public static final float MAGNET_RADIUS_BONUS = 1f;

    public final int clientIndex;
    /** Id сутностей 1..4 зарезервовані за гравцями. */
    public final int entityId;
    public final Hero hero;
    public final Loadout loadout;
    public final HeroStats stats;
    /** Сума вузлів дерева прокачки за {@link Talents.Effect#ordinal()}. */
    private final float[] talentBonus = new float[Talents.Effect.values().length];
    /** Числа кожної зброї за {@link Weapon#ordinal()}: основна залежить від покупки, решта — звичайна. */
    private final WeaponStats[] weaponStats = new WeaponStats[Weapon.values().length];
    public float posX;
    public float posY;
    public float velX;
    public float velY;
    public int aimAngle;
    public int hp;
    public int state = PlayerState.STATE_ALIVE;

    // ---- зброя й апгрейди ----
    /** Рівень кожного апгрейду за {@link Upgrade#ordinal()}; 0 — не взято. */
    public final int[] upgradeLevels = new int[Upgrade.values().length];
    /** Тік, з якого кожна зброя (за {@link Weapon#ordinal()}) знову може стріляти. */
    public final int[] nextFireTick = new int[Weapon.values().length];

    // ---- досвід ----
    public int level = 1;
    public int xp;
    /** Скільки рівнів отримано, але апгрейд за них ще не обрано. */
    public int pendingLevelUps;
    /** Відкрита пропозиція апгрейдів (0 — немає) і її варіанти. */
    public int offerId;
    public final int[] offer = new int[3];

    // ---- таймери ----
    /** До цього тіку дотики ворогів не ранять — інакше натовп «з'їв» би гравця за кадр. */
    public int invulnerableUntilTick;
    /** Після цього тіку гравець, якого не підняли, вибуває до наступної хвилі. */
    public int downedUntilTick;
    /** Скільки тіків поспіль поруч стоїть живий товариш. */
    public int reviveProgressTicks;

    // ---- статистика для MATCH_END ----
    public int kills;
    public long damageDealt;
    public long damageReceived;
    public int experienceGained;
    public int survivalTicks;

    // ---- дерево прокачки ----
    /** Скільки разів била основна зброя — для «кожного четвертого удару». */
    public int mainAttacks;
    /** «Друге дихання» ще не спрацювало в цій хвилі. */
    public boolean secondWindReady = true;

    public PlayerEntity(int clientIndex, float spawnX, float spawnY) {
        this(clientIndex, Loadout.basic(Hero.DEFAULT), spawnX, spawnY);
    }

    public PlayerEntity(int clientIndex, Loadout loadout, float spawnX, float spawnY) {
        this.clientIndex = clientIndex;
        this.entityId = clientIndex + 1;
        this.loadout = loadout;
        this.hero = loadout.hero();
        this.stats = HeroStats.of(hero);
        for (int i = 0; i < Talents.COUNT; i++) {
            if (loadout.has(i)) {
                Talents.Node node = Talents.node(hero, i);
                talentBonus[node.effect().ordinal()] += node.value();
            }
        }
        for (Weapon weapon : Weapon.values()) {
            weaponStats[weapon.ordinal()] = weapon == stats.weapon()
                    ? WeaponStats.of(loadout).withTalents(talent(Talents.Effect.REACH), talent(Talents.Effect.ARC),
                            Math.round(talent(Talents.Effect.PIERCE)))
                    : WeaponStats.of(weapon);
        }
        this.hp = maxHp();
        this.posX = spawnX;
        this.posY = spawnY;
        upgradeLevels[Upgrade.forWeapon(stats.weapon()).ordinal()] = 1; // основна зброя є одразу
    }

    public boolean isAlive() {
        return state == PlayerState.STATE_ALIVE;
    }

    public int upgradeLevel(Upgrade upgrade) {
        return upgradeLevels[upgrade.ordinal()];
    }

    public int weaponLevel(Weapon weapon) {
        return upgradeLevels[Upgrade.forWeapon(weapon).ordinal()];
    }

    public WeaponStats weaponStats(Weapon weapon) {
        return weaponStats[weapon.ordinal()];
    }

    /** Сума вузлів дерева з таким ефектом; 0 — жодного не взято. */
    public float talent(Talents.Effect effect) {
        return talentBonus[effect.ordinal()];
    }

    public boolean wears(Gear amulet) {
        return loadout.amulet() == amulet;
    }

    public int maxHp() {
        float bonus = (wears(Gear.GUARDIAN_AMULET) ? GUARDIAN_HP_BONUS : 0f) + talent(Talents.Effect.MAX_HP);
        return Math.round(stats.maxHp() * (1 + bonus)) + 20 * upgradeLevel(Upgrade.MAX_HP);
    }

    /** Швидкість руху, м/с. <b>Множник апгрейду має збігатися з C#</b> — від нього залежить prediction. */
    public float moveSpeed() {
        return baseMoveSpeed() * (1 + 0.08f * upgradeLevel(Upgrade.MOVE_SPEED));
    }

    /** Швидкість без апгрейдів. Її сервер надсилає клієнтові числом, тож про амулет клієнт знати не мусить. */
    public float baseMoveSpeed() {
        return stats.moveSpeed() * (1 + (wears(Gear.WIND_AMULET) ? WIND_SPEED_BONUS : 0f) + talent(Talents.Effect.MOVE_SPEED));
    }

    /** Чи можна запропонувати апгрейд: не на максимумі і це не основна зброя іншого героя. */
    public boolean canTake(Upgrade upgrade) {
        return upgradeLevel(upgrade) < upgrade.maxLevel
                && (upgrade.weapon == null || !upgrade.weapon.manual() || upgrade.weapon == stats.weapon());
    }

    public float might() {
        return 1 + 0.1f * upgradeLevel(Upgrade.MIGHT) + talent(Talents.Effect.DAMAGE);
    }

    public float cooldownFactor() {
        return (1 - 0.08f * upgradeLevel(Upgrade.HASTE)) * (1 - talent(Talents.Effect.COOLDOWN));
    }

    public float pickupRadius() {
        return BASE_PICKUP_RADIUS + (wears(Gear.MAGNET_AMULET) ? MAGNET_RADIUS_BONUS : 0f) + 0.75f * upgradeLevel(Upgrade.MAGNET)
                + talent(Talents.Effect.PICKUP);
    }

    /** Досвід до наступного рівня: 5, 10, 15… — рівні приходять часто на початку і рідше згодом. */
    public static int experienceToNext(int level) {
        return 5 * level;
    }

    public PlayerState toSnapshot() {
        return new PlayerState(clientIndex, entityId, posX, posY, velX, velY, aimAngle,
                Math.min(hp, 1023), Math.min(maxHp(), 1023), state,
                Math.min(level, 63), Math.min(xp, 0xFFFF), Math.min(experienceToNext(level), 0xFFFF));
    }
}
