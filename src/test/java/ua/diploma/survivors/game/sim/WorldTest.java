package ua.diploma.survivors.game.sim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.game.ServerConfig;
import ua.diploma.survivors.game.ServerConfig.SpawnMode;
import ua.diploma.survivors.protocol.Gear;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.Loadout;
import ua.diploma.survivors.protocol.message.GameEvent;
import ua.diploma.survivors.protocol.message.GameplayMessages.ChestBonus;
import ua.diploma.survivors.protocol.message.GameplayMessages.ChestOpened;
import ua.diploma.survivors.protocol.message.GameplayMessages.FinalStatus;
import ua.diploma.survivors.protocol.message.GameplayMessages.MatchEnd;
import ua.diploma.survivors.protocol.message.GameplayMessages.Outcome;
import ua.diploma.survivors.protocol.message.InputCommand;
import ua.diploma.survivors.protocol.message.SnapshotMessage.EnemyState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PickupState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PlayerState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.ProjectileState;
import ua.diploma.survivors.protocol.replication.Quantization;

class WorldTest {

    private static final ServerConfig.Simulation SIMULATION =
            new ServerConfig.Simulation(30, 2, 1, 50f, "none", 512, 256, 512);
    /** Режим frozen з нулем ворогів: світ нікого не спавнить сам, вороги — лише ті, кого поставив тест. */
    private static final ServerConfig.Spawning NO_SPAWNING = new ServerConfig.Spawning(SpawnMode.FROZEN, 0, 0, 0, 60);
    private static final ServerConfig.MatchRules RULES = new ServerConfig.MatchRules(30, 3, 600, 5, false);
    private static final InputCommand[] IDLE = new InputCommand[World.MAX_PLAYERS];
    private static final InputCommand[] FIRE_EAST = {new InputCommand(0, 0, 0, InputCommand.FIRE, 0), null, null, null};

    private final RecordingListener listener = new RecordingListener();
    private final World world = new World(SIMULATION, NO_SPAWNING, RULES, 1, listener);

    // ------------------------------------------------------------------------------------
    // Вороги
    // ------------------------------------------------------------------------------------

    @Test
    void enemyWalksTowardsNearestPlayer() {
        world.addPlayer(0, 0, 0);
        world.addPlayer(1, 40, 40);
        int enemy = world.enemies().spawn(EnemyArchetype.GRUNT, 10, 0, 0);

        stepTicks(30, IDLE);

        // За секунду — рівно на швидкість типу ближче до гравця 0, а не до далекого гравця 1.
        assertThat(world.enemies().posX[enemy]).isCloseTo(10 - EnemyArchetype.GRUNT.speed, within(1e-3f));
        assertThat(world.enemies().posY[enemy]).isZero();
    }

    @Test
    void crowdDoesNotCollapseIntoOnePoint() {
        // Двадцять ворогів в одній точці і жодного гравця: лишається тільки розштовхування.
        for (int i = 0; i < 20; i++) {
            world.enemies().spawn(EnemyArchetype.GRUNT, 10, 10, 0);
        }

        stepTicks(90, IDLE);

        float minDistance = Float.MAX_VALUE;
        for (int i = 0; i < 20; i++) {
            for (int j = i + 1; j < 20; j++) {
                float dx = world.enemies().posX[i] - world.enemies().posX[j];
                float dy = world.enemies().posY[i] - world.enemies().posY[j];
                minDistance = Math.min(minDistance, (float) Math.hypot(dx, dy));
            }
        }
        assertThat(minDistance).isGreaterThan(EnemyArchetype.GRUNT.radius * 2 * 0.8f);
    }

    @Test
    void wavesStartOnScheduleAndBringMoreEnemies() {
        World waves = new World(SIMULATION, new ServerConfig.Spawning(SpawnMode.WAVES, 0, 400, 4, 2), RULES, 3, listener);
        waves.addPlayer(0, 0, 0);

        waves.step(IDLE);
        assertThat(listener.waves).containsExactly(1);
        assertThat(waves.enemies().count()).as("no more than spawnPerTick at once").isEqualTo(4);

        for (int t = 0; t < 59; t++) {
            waves.step(IDLE);
        }
        assertThat(waves.enemies().count()).as("wave 1 target").isEqualTo(12);

        waves.step(IDLE); // 61-й тік — минули 2 с першої хвилі
        assertThat(listener.waves).containsExactly(1, 2);
        for (int t = 0; t < 10; t++) {
            waves.step(IDLE);
        }
        assertThat(waves.enemies().count()).as("wave 2 target").isEqualTo(22);
    }

    @Test
    void frozenModeKeepsEnemyCountConstant() {
        World frozen = new World(SIMULATION, new ServerConfig.Spawning(SpawnMode.FROZEN, 30, 0, 10, 60), RULES, 3, listener);
        frozen.addPlayer(0, 0, 0);
        stepTicks(frozen, 5);
        assertThat(frozen.enemies().count()).isEqualTo(30);

        for (int i = 0; i < 10; i++) {
            frozen.enemies().kill(i, frozen.tick());
        }
        stepTicks(frozen, 2);
        assertThat(frozen.enemies().count()).isEqualTo(30);
        assertThat(listener.waves).as("no waves in frozen mode").isEmpty();
    }

    // ------------------------------------------------------------------------------------
    // Зброя
    // ------------------------------------------------------------------------------------

    @Test
    void boltKillsEnemyAndCrystalDrops() {
        PlayerEntity player = world.addPlayer(0, 0, 0);
        int enemy = world.enemies().spawn(EnemyArchetype.GRUNT, 6, 0, 0);

        List<GameEvent> events = new ArrayList<>();
        for (int t = 0; t < 60 && world.enemies().alive[enemy]; t++) {
            world.step(FIRE_EAST);
            events.addAll(world.events());
        }

        assertThat(world.enemies().alive[enemy]).isFalse();
        assertThat(events).contains(new GameEvent.EnemyKilled(enemy, 0));
        assertThat(events).filteredOn(GameEvent.Hit.class::isInstance).hasSizeBetween(2, 3);
        assertThat(player.kills).isEqualTo(1);
        assertThat(player.damageDealt).isEqualTo(30);
        assertThat(world.pickups().count()).isEqualTo(1);
    }

    @Test
    void fireRateIsLimitedByWeaponCooldown() {
        world.addPlayer(0, 0, 0);
        InputCommand[] fireNorth = {new InputCommand(0, 0, InputCommand.AIM_STEPS / 4, InputCommand.FIRE, 0), null, null, null};

        stepTicks(30, fireNorth);

        // 0,3 с перезарядки при 30 тіках/с — постріл кожен 9-й тік: 4 кулі за секунду.
        assertThat(world.projectiles().count()).isEqualTo(4);
    }

    @Test
    void laserHitsInstantlyAndReportsBeam() {
        PlayerEntity player = onlyWeapon(world.addPlayer(0, 0, 0), Weapon.LASER);
        int enemy = world.enemies().spawn(EnemyArchetype.GRUNT, 8, 0, 0);

        world.step(FIRE_EAST);

        assertThat(world.enemies().hp[enemy]).isLessThanOrEqualTo(30 - Weapon.LASER.damage);
        assertThat(world.projectiles().count()).as("hitscan has no projectiles").isZero();
        GameEvent.Hitscan beam = (GameEvent.Hitscan) world.events().stream()
                .filter(GameEvent.Hitscan.class::isInstance).findFirst().orElseThrow();
        // Промінь закінчується на краю ворога, а не летить на всю дальність.
        assertThat(beam.length()).isCloseTo(8 - EnemyArchetype.GRUNT.radius, within(0.1f));
        assertThat(player.damageDealt).isPositive();
    }

    @Test
    void swordHitsEveryoneInArcAndPushesThemBack() {
        PlayerEntity knight = world.addPlayer(0, Hero.KNIGHT, 0, 0);
        int ahead = world.enemies().spawn(EnemyArchetype.BRUTE, 2, 0, 0);
        int aside = world.enemies().spawn(EnemyArchetype.BRUTE, 1.5f, 1.8f, 0);
        int behind = world.enemies().spawn(EnemyArchetype.BRUTE, -2, 0, 0);
        int tooFar = world.enemies().spawn(EnemyArchetype.BRUTE, 4, 0, 0);

        world.step(FIRE_EAST);

        float full = EnemyArchetype.BRUTE.baseHp;
        assertThat(world.enemies().hp[ahead]).isLessThanOrEqualTo(full - Weapon.SWORD.damage);
        assertThat(world.enemies().hp[aside]).isLessThanOrEqualTo(full - Weapon.SWORD.damage);
        assertThat(world.enemies().hp[behind]).isEqualTo(full);
        assertThat(world.enemies().hp[tooFar]).isEqualTo(full);
        assertThat(world.enemies().posX[ahead]).as("pushed away despite walking to the player").isGreaterThan(2.2f);
        assertThat(world.events()).contains(new GameEvent.MeleeSwing(0, 0));
        assertThat(world.projectiles().count()).isZero();
        assertThat(knight.damageDealt).isPositive();
    }

    /** Дуга переходить через кут ±180°: саме там наївне порівняння кутів помиляється. */
    @Test
    void swordArcWorksAcrossAngleWrap() {
        world.addPlayer(0, Hero.KNIGHT, 0, 0);
        int enemy = world.enemies().spawn(EnemyArchetype.BRUTE, -2, -0.3f, 0);
        InputCommand west = new InputCommand(0, 0, InputCommand.AIM_STEPS / 2 - 40, InputCommand.FIRE, 0);

        world.step(new InputCommand[]{west, null, null, null});

        assertThat(world.enemies().hp[enemy]).isLessThan(EnemyArchetype.BRUTE.baseHp);
    }

    @Test
    void axeFliesThroughSeveralEnemiesHittingEachOnce() {
        world.addPlayer(0, Hero.DWARF, 0, 0);
        int[] row = new int[5];
        for (int i = 0; i < row.length; i++) {
            row[i] = world.enemies().spawn(EnemyArchetype.BRUTE, 2 + i * 1.5f, 0, 0);
        }
        List<GameEvent> events = new ArrayList<>();
        world.step(FIRE_EAST);
        events.addAll(world.events());
        for (int t = 0; t < 25; t++) {
            world.step(IDLE);
            events.addAll(world.events());
        }

        List<Integer> hit = events.stream().filter(GameEvent.Hit.class::isInstance).map(GameEvent.Hit.class::cast)
                .filter(h -> !h.targetIsPlayer()).map(GameEvent.Hit::targetId).toList();
        assertThat(hit).as("level 1 axe pierces three, each once").containsExactly(row[0], row[1], row[2]);
        assertThat(world.projectiles().count()).isZero();
    }

    @Test
    void heroesDifferInHealthSpeedAndWeapon() {
        for (Hero hero : Hero.values()) {
            PlayerEntity player = new PlayerEntity(0, Loadout.basic(hero), 0, 0);
            assertThat(player.hp).isEqualTo(player.maxHp()).isEqualTo(HeroStats.of(hero).maxHp());
            assertThat(player.moveSpeed()).isEqualTo(HeroStats.of(hero).moveSpeed());
            assertThat(player.upgradeLevel(Upgrade.forWeapon(HeroStats.of(hero).weapon()))).isEqualTo(1);
        }
        assertThat(Stream.of(Hero.values()).map(h -> HeroStats.of(h).weapon())).doesNotHaveDuplicates();
    }

    @Test
    void mainWeaponOfAnotherHeroIsNeverOffered() {
        PlayerEntity knight = new PlayerEntity(0, Loadout.basic(Hero.KNIGHT), 0, 0);
        assertThat(Stream.of(Upgrade.values()).filter(knight::canTake))
                .contains(Upgrade.SWORD, Upgrade.NOVA, Upgrade.AURA)
                .doesNotContain(Upgrade.BOLT, Upgrade.LASER, Upgrade.AXE);
    }

    @Test
    void returningPlayerKeepsHeroAndUpgrades() {
        PlayerEntity first = world.addPlayer(0, Hero.MAGE, 0, 0);
        first.upgradeLevels[Upgrade.MIGHT.ordinal()] = 2;
        world.removePlayer(0);

        PlayerEntity again = world.addPlayer(0, Hero.KNIGHT, 5, 5);

        assertThat(again.hero).isEqualTo(Hero.MAGE);
        assertThat(again.upgradeLevel(Upgrade.MIGHT)).isEqualTo(2);
    }

    @Test
    void piercingNeverExceedsHitMemory() {
        Stream<WeaponStats> thrown = Stream.concat(
                Stream.of(Weapon.BOLT, Weapon.NOVA, Weapon.AXE).map(WeaponStats::of),
                Stream.of(Gear.LONGBOW, Gear.TRIPLE_BOW, Gear.GIANT_AXE, Gear.HATCHETS)
                        .map(g -> WeaponStats.of(new Loadout(g.hero, g, null))));
        assertThat(thrown).allSatisfy(stats ->
                assertThat(stats.pierceAt(Weapon.MAX_LEVEL)).isBetween(1, ProjectileStore.MAX_PIERCE));
    }

    // ------------------------------------------------------------------------------------
    // Спорядження
    // ------------------------------------------------------------------------------------

    /** Покупка — це інший стиль, а не сила: шкода в секунду по одній цілі не більша за звичайну на чверть. */
    @Test
    void boughtWeaponsAreNotMuchStrongerThanBasicOnes() {
        for (Gear gear : Gear.values()) {
            if (gear.isAmulet()) {
                continue;
            }
            WeaponStats basic = WeaponStats.of(Loadout.basic(gear.hero));
            WeaponStats bought = WeaponStats.of(new Loadout(gear.hero, gear, null));
            assertThat(bought).as(gear.name()).isNotEqualTo(basic);
            assertThat(damagePerSecond(bought)).as(gear.name()).isLessThanOrEqualTo(damagePerSecond(basic) * 1.25f);
        }
    }

    private static float damagePerSecond(WeaponStats stats) {
        return stats.damage() * stats.shots() / stats.cooldownSeconds();
    }

    @Test
    void spearReachesFartherButOnlyStraightAhead() {
        world.addPlayer(0, new Loadout(Hero.KNIGHT, Gear.SPEAR, null), 0, 0);
        int far = world.enemies().spawn(EnemyArchetype.BRUTE, 4, 0, 0);
        int aside = world.enemies().spawn(EnemyArchetype.BRUTE, 1.5f, 1.8f, 0);

        world.step(FIRE_EAST);

        assertThat(world.enemies().hp[far]).isLessThan(EnemyArchetype.BRUTE.baseHp);
        assertThat(world.enemies().hp[aside]).isEqualTo(EnemyArchetype.BRUTE.baseHp);
    }

    @Test
    void tripleBowShootsThreeArrowsAtOnce() {
        world.addPlayer(0, new Loadout(Hero.ARCHER, Gear.TRIPLE_BOW, null), 0, 0);
        world.step(FIRE_EAST);
        assertThat(world.projectiles().count()).isEqualTo(3);
        assertThat(world.projectiles().dirY[0]).isNegative();
        assertThat(world.projectiles().dirY[1]).isCloseTo(0, within(1e-5f));
        assertThat(world.projectiles().dirY[2]).isPositive();
    }

    @Test
    void stormStaffBurnsEveryoneOnTheWay() {
        for (boolean lagCompensation : new boolean[] {false, true}) {
            World w = new World(SIMULATION, NO_SPAWNING, RULES, 1, listener, lagCompensation);
            w.addPlayer(0, new Loadout(Hero.MAGE, Gear.STORM_STAFF, null), 0, 0);
            int first = w.enemies().spawn(EnemyArchetype.BRUTE, 4, 0, 0);
            int second = w.enemies().spawn(EnemyArchetype.BRUTE, 7, 0, 0);
            int tooFar = w.enemies().spawn(EnemyArchetype.BRUTE, 13, 0, 0);
            w.step(IDLE);

            w.step(new InputCommand[] {new InputCommand(0, 0, 0, InputCommand.FIRE, w.tick()), null, null, null});

            assertThat(w.enemies().hp[first]).isLessThan(EnemyArchetype.BRUTE.baseHp);
            assertThat(w.enemies().hp[second]).isLessThan(EnemyArchetype.BRUTE.baseHp);
            assertThat(w.enemies().hp[tooFar]).isEqualTo(EnemyArchetype.BRUTE.baseHp);
        }
    }

    @Test
    void amuletsGiveSmallPermanentBonuses() {
        PlayerEntity basic = wearing(null);
        assertThat(wearing(Gear.GUARDIAN_AMULET).maxHp()).isGreaterThan(basic.maxHp())
                .isLessThanOrEqualTo(Math.round(basic.maxHp() * 1.25f));
        assertThat(wearing(Gear.GUARDIAN_AMULET).hp).isEqualTo(wearing(Gear.GUARDIAN_AMULET).maxHp());
        assertThat(wearing(Gear.WIND_AMULET).moveSpeed()).isGreaterThan(basic.moveSpeed());
        assertThat(wearing(Gear.MAGNET_AMULET).pickupRadius()).isGreaterThan(basic.pickupRadius());
        assertThat(Stream.of(Gear.values()).filter(Gear::isAmulet).map(g -> wearing(g).might()))
                .containsOnly(basic.might());
    }

    private static PlayerEntity wearing(Gear amulet) {
        return new PlayerEntity(0, new Loadout(Hero.KNIGHT, null, amulet), 0, 0);
    }

    @Test
    void medicRevivesTwiceAsFast() {
        assertThat(ticksToRevive(null)).isEqualTo(90);
        assertThat(ticksToRevive(Gear.MEDIC_AMULET)).isEqualTo(45);
    }

    private static int ticksToRevive(Gear amulet) {
        World w = new World(SIMULATION, NO_SPAWNING, RULES, 1, new RecordingListener());
        PlayerEntity downed = w.addPlayer(0, 0, 0);
        w.addPlayer(1, new Loadout(Hero.KNIGHT, null, amulet), 1, 0);
        downed.hp = 0;
        downed.state = PlayerState.STATE_DOWNED;
        downed.downedUntilTick = Integer.MAX_VALUE;
        int ticks = 0;
        while (!downed.isAlive() && ticks < 1000) {
            w.step(IDLE);
            ticks++;
        }
        return ticks;
    }

    @Test
    void dragonHeartHealsWhenNextWaveBegins() {
        World w = new World(SIMULATION, new ServerConfig.Spawning(SpawnMode.WAVES, 0, 0, 0, 1), RULES, 1, listener);
        PlayerEntity wearer = w.addPlayer(0, new Loadout(Hero.KNIGHT, null, Gear.DRAGON_HEART), 0, 0);
        PlayerEntity other = w.addPlayer(1, Hero.KNIGHT, 5, 0);
        w.step(IDLE);
        wearer.hp = other.hp = 50;

        while (w.wave() < 2) {
            w.step(IDLE);
        }

        assertThat(wearer.hp).isEqualTo(50 + Math.round(wearer.maxHp() * 0.25f));
        assertThat(other.hp).isEqualTo(50);
    }

    @Test
    void novaFiresRingWithoutButton() {
        onlyWeapon(world.addPlayer(0, 0, 0), Weapon.NOVA);
        world.step(IDLE);
        assertThat(world.projectiles().count()).isEqualTo(Weapon.NOVA.novaCount(1));
    }

    @Test
    void auraDamagesOnlyEnemiesInRadius() {
        onlyWeapon(world.addPlayer(0, 0, 0), Weapon.AURA);
        int near = world.enemies().spawn(EnemyArchetype.BRUTE, 2f, 0, 0);
        int far = world.enemies().spawn(EnemyArchetype.BRUTE, 0, 6f, 0);

        world.step(IDLE);

        assertThat(world.enemies().hp[near]).isEqualTo(EnemyArchetype.BRUTE.baseHp - Weapon.AURA.damage);
        assertThat(world.enemies().hp[far]).isEqualTo(EnemyArchetype.BRUTE.baseHp);
    }

    @Test
    void projectileEventsLetClientReproduceServerTrajectory() {
        world.addPlayer(0, 0.123f, -0.456f);
        InputCommand[] fireNorthEast = {new InputCommand(0, 0, 500, InputCommand.FIRE, 0), null, null, null};
        world.step(fireNorthEast);
        GameEvent.ProjectileSpawned spawned = (GameEvent.ProjectileSpawned) world.events().stream()
                .filter(GameEvent.ProjectileSpawned.class::isInstance).findFirst().orElseThrow();
        assertThat(spawned.direction()).isEqualTo(500);
        // Старт — на сітці протоколу, тож подія переносить його без втрат.
        assertThat(Quantization.snapPosition(spawned.originX())).isEqualTo(spawned.originX());

        // Клієнт рахує позицію за формулою з події — і отримує те саме, що сервер.
        float angle = Quantization.dequantizeAngle(spawned.direction(), InputCommand.AIM_BITS);
        int slot = spawned.slot();
        List<GameEvent> later = new ArrayList<>();
        for (int t = 0; t < 10; t++) {
            int ticks = world.tick() - spawned.spawnTick();
            float expectedX = spawned.originX() + (float) Math.cos(angle) * Weapon.BOLT.projectileSpeed / 30f * ticks;
            float expectedY = spawned.originY() + (float) Math.sin(angle) * Weapon.BOLT.projectileSpeed / 30f * ticks;
            assertThat(world.projectiles().posX[slot]).isCloseTo(expectedX, within(1e-3f));
            assertThat(world.projectiles().posY[slot]).isCloseTo(expectedY, within(1e-3f));
            world.step(IDLE);
            later.addAll(world.events());
        }
        for (int t = 0; t < 60; t++) {
            world.step(IDLE);
            later.addAll(world.events());
        }
        assertThat(later).contains(new GameEvent.ProjectileDespawned(slot, GameEvent.ProjectileDespawned.EXPIRED));
    }

    @Test
    void lagCompensationHitsWhereShooterSawTheEnemy() {
        // Ворог біжить на північ, до гравця 1, і перетинає промінь стрільця (гравець 0, ціль — схід)
        // лише на самому початку. Через 6 тіків він уже на 0,84 м північніше — по поточних позиціях
        // лазер промахується, а з компенсацією влучає туди, де стрілець бачив ворога.
        assertThat(laserDamageAfterRunnerMoved(false)).isZero();
        assertThat(laserDamageAfterRunnerMoved(true)).isPositive();
    }

    private static float laserDamageAfterRunnerMoved(boolean lagCompensation) {
        World w = new World(SIMULATION, NO_SPAWNING, RULES, 1, WorldListener.NONE, lagCompensation);
        onlyWeapon(w.addPlayer(0, 0, 0), Weapon.LASER);
        w.addPlayer(1, 8, 6);
        int runner = w.enemies().spawn(EnemyArchetype.RUNNER, 8, 0, 0);
        stepTicks(w, 6);
        // Клієнт бачив снапшот тіку 1 — тоді ворог був на 0,14 м від променя.
        int[] viewTicks = {1, 1, 0, 0};
        w.step(FIRE_EAST, viewTicks);
        if (lagCompensation) {
            assertThat(w.compensatedShots()).isEqualTo(1);
        }
        return EnemyArchetype.RUNNER.baseHp - w.enemies().hp[runner];
    }

    @Test
    void lagCompensationHurtsOnlyWhenEnemyTouchesOnScreen() {
        // Гравець бачить ворогів на 5 тіків у минулому. Ворог біжить на нього; без компенсації він
        // ранить, щойно торкнувся на сервері, з компенсацією — лише коли торкнувся й на екрані.
        int plain = ticksUntilContactHit(false);
        int compensated = ticksUntilContactHit(true);
        assertThat(compensated - plain).isBetween(3, 6);
    }

    private static int ticksUntilContactHit(boolean lagCompensation) {
        World w = new World(SIMULATION, NO_SPAWNING, RULES, 1, WorldListener.NONE, lagCompensation);
        PlayerEntity player = w.addPlayer(0, 0, 0);
        w.enemies().spawn(EnemyArchetype.RUNNER, 3, 0, 0);
        for (int t = 1; t <= 60; t++) {
            w.step(new InputCommand[4], new int[]{Math.max(0, w.tick() - 4), 0, 0, 0});
            if (player.damageReceived > 0) {
                return t;
            }
        }
        throw new AssertionError("enemy never hit");
    }

    // ------------------------------------------------------------------------------------
    // Дерево прокачки
    // ------------------------------------------------------------------------------------

    private static final int OFFENSE = 0b11111, DEFENSE = OFFENSE << 5, SUPPORT = OFFENSE << 10;

    @Test
    void everyFourthSwingHitsTwiceAsHard() {
        world.addPlayer(0, new Loadout(Hero.KNIGHT, null, null, OFFENSE), 0, 0);
        int brute = world.enemies().spawn(EnemyArchetype.BRUTE, 1.5f, 0, 0);
        world.enemies().hp[brute] = 1e6f;
        List<GameEvent.Hit> hits = new ArrayList<>();
        for (int t = 0; t < 8 * 16; t++) {
            world.enemies().posX[brute] = 1.5f; // меч відкидає — повертаємо під удар
            world.enemies().posY[brute] = 0;
            world.step(FIRE_EAST);
            world.events().stream().filter(e -> e instanceof GameEvent.Hit h && !h.targetIsPlayer())
                    .forEach(e -> hits.add((GameEvent.Hit) e));
        }
        assertThat(hits).hasSizeGreaterThanOrEqualTo(8);
        float base = Weapon.SWORD.damage * 1.16f; // два вузли по +8 %
        for (int i = 0; i < 8; i++) {
            GameEvent.Hit hit = hits.get(i);
            float expected = base * (i % 4 == 3 ? 2 : 1) * (hit.crit() ? Weapon.CRIT_MULTIPLIER : 1);
            assertThat((float) hit.damage()).as("hit %d", i).isCloseTo(expected, within(1f));
        }
    }

    @Test
    void secondWindSavesOncePerWaveAndArmorSoftensHits() {
        PlayerEntity knight = world.addPlayer(0, new Loadout(Hero.KNIGHT, null, null, DEFENSE), 0, 0);
        assertThat(knight.maxHp()).isEqualTo(Math.round(180 * 1.2f));
        knight.hp = 5;
        world.enemies().spawn(EnemyArchetype.BRUTE, 0.5f, 0, 0);
        world.step(IDLE);
        assertThat(knight.isAlive()).isTrue();
        assertThat(knight.hp).isEqualTo(Math.round(knight.maxHp() * 0.3f));

        // Друге дихання вже витрачено: тепер удар валить, а броня зрізала 20 % від 20 шкоди.
        knight.hp = 100;
        knight.invulnerableUntilTick = 0;
        world.step(IDLE);
        assertThat(knight.damageReceived).isEqualTo(16);
        knight.hp = 3;
        knight.invulnerableUntilTick = 0;
        world.step(IDLE);
        assertThat(knight.state).isEqualTo(PlayerState.STATE_DOWNED);
    }

    @Test
    void rallyStrengthensEveryoneNearby() {
        World w = new World(SIMULATION, NO_SPAWNING, RULES, 1, WorldListener.NONE, false);
        w.addPlayer(0, new Loadout(Hero.MAGE, null, null, SUPPORT), 0, 0);
        PlayerEntity archer = w.addPlayer(1, Hero.ARCHER, 1, 0);
        PlayerEntity far = w.addPlayer(2, Hero.ARCHER, 30, 0);
        int near = w.enemies().spawn(EnemyArchetype.BRUTE, 4, 0, 0);
        int alone = w.enemies().spawn(EnemyArchetype.BRUTE, 33, 0, 0);
        InputCommand fire = new InputCommand(0, 0, 0, InputCommand.FIRE, 0);
        w.step(new InputCommand[]{null, fire, fire, null});
        float[] damage = new float[2]; // без критів: шанс криту випадковий
        for (int t = 0; t < 10; t++) {
            w.step(IDLE);
            for (GameEvent e : w.events()) {
                if (e instanceof GameEvent.Hit h && !h.targetIsPlayer() && (h.targetId() == near || h.targetId() == alone)) {
                    damage[h.targetId() == near ? 0 : 1] = h.damage() / (h.crit() ? Weapon.CRIT_MULTIPLIER : 1);
                }
            }
        }
        assertThat(archer.damageDealt).isPositive();
        assertThat(far.damageDealt).isPositive();
        assertThat(damage[0] / damage[1]).isCloseTo(1.1f, within(0.02f));
    }

    // ------------------------------------------------------------------------------------
    // Досвід і апгрейди
    // ------------------------------------------------------------------------------------

    @Test
    void collectingCrystalsGivesLevelAndUpgradeOffer() {
        PlayerEntity player = world.addPlayer(0, 0, 0);
        world.pickups().spawn(0.5f, 0, 7, 0, 1000);

        world.step(IDLE);

        assertThat(world.pickups().count()).isZero();
        assertThat(player.level).isEqualTo(2);
        assertThat(player.xp).isEqualTo(2);
        assertThat(player.experienceGained).isEqualTo(7);
        assertThat(listener.offers).hasSize(1);
        int[] offer = listener.offers.get(0);
        assertThat(offer[0]).isEqualTo(player.offerId);
        assertThat(new int[]{offer[1], offer[2], offer[3]}).doesNotHaveDuplicates();
    }

    @Test
    void choosingUpgradeAppliesItAndRejectsStaleChoice() {
        PlayerEntity player = world.addPlayer(0, 0, 0);
        world.pickups().spawn(0, 0, 15, 0, 1000); // 15 XP = два рівні: 5 + 10
        world.step(IDLE);
        assertThat(player.pendingLevelUps).isEqualTo(2);

        int firstOffer = player.offerId;
        Upgrade chosen = Upgrade.byId(player.offer[1]);
        int levelBefore = player.upgradeLevel(chosen);
        assertThat(world.chooseUpgrade(0, firstOffer, 1)).isTrue();

        assertThat(player.upgradeLevel(chosen)).isEqualTo(levelBefore + 1);
        assertThat(listener.applied).containsExactly(new int[]{0, chosen.id, levelBefore + 1});
        assertThat(player.offerId).as("second level-up gets its own offer").isNotIn(0, firstOffer);
        assertThat(world.chooseUpgrade(0, firstOffer, 0)).as("stale offer").isFalse();
        assertThat(world.chooseUpgrade(0, player.offerId, 3)).as("bad index").isFalse();
    }

    @Test
    void moveSpeedUpgradeMakesPlayerFaster() {
        PlayerEntity player = world.addPlayer(0, 0, 0);
        player.upgradeLevels[Upgrade.MOVE_SPEED.ordinal()] = 2;
        InputCommand[] right = {new InputCommand(127, 0, 0, 0, 0), null, null, null};

        stepTicks(30, right);

        assertThat(player.posX).isCloseTo(6f * 1.16f, within(1e-3f));
    }

    // ------------------------------------------------------------------------------------
    // Падіння, підйом, смерть
    // ------------------------------------------------------------------------------------

    @Test
    void downedPlayerWithoutHelpDiesAndTeamIsWiped() {
        PlayerEntity player = world.addPlayer(0, 0, 0);
        world.enemies().spawn(EnemyArchetype.GRUNT, 0.5f, 0, 0);

        int downedAt = stepUntil(GameEvent.PlayerDowned.class, 600);
        // 100 HP по 10 за удар, удар раз на 0,5 с → падає приблизно на 5-й секунді.
        assertThat(downedAt).isBetween(130, 160);
        assertThat(player.hp).isZero();
        assertThat(world.isWiped()).as("nobody left standing").isTrue();

        int diedAt = stepUntil(GameEvent.PlayerDied.class, 600);
        assertThat(diedAt - downedAt).isEqualTo(15 * 30);
        assertThat(player.state).isEqualTo(PlayerState.STATE_DEAD);
    }

    @Test
    void allyStandingNearbyRevivesDownedPlayer() {
        PlayerEntity victim = world.addPlayer(0, 0, 0);
        PlayerEntity helper = world.addPlayer(1, 1f, 0);
        int enemy = world.enemies().spawn(EnemyArchetype.GRUNT, -0.5f, 0, 0);

        int downedAt = stepUntil(GameEvent.PlayerDowned.class, 600);
        world.enemies().kill(enemy, world.tick()); // прибираємо ворога, щоб не заважав рятувати
        assertThat(world.isWiped()).isFalse();

        int revivedAt = stepUntil(GameEvent.PlayerRevived.class, 600);
        assertThat(revivedAt - downedAt).isEqualTo(3 * 30);
        assertThat(victim.isAlive()).isTrue();
        assertThat(victim.hp).isEqualTo(30);
        assertThat(helper.isAlive()).isTrue();
    }

    @Test
    void invulnerablePlayersTakeNoDamage() {
        World safe = new World(SIMULATION, NO_SPAWNING, new ServerConfig.MatchRules(30, 3, 600, 5, true), 1, listener);
        PlayerEntity player = safe.addPlayer(0, 0, 0);
        safe.enemies().spawn(EnemyArchetype.BRUTE, 0.5f, 0, 0);
        stepTicks(safe, 300);
        assertThat(player.hp).isEqualTo(player.maxHp());
    }

    // ------------------------------------------------------------------------------------
    // Підсумки і детермінізм
    // ------------------------------------------------------------------------------------

    @Test
    void resultsDistinguishSurvivorsAndLeavers() {
        world.addPlayer(0, 0, 0);
        world.addPlayer(2, 1, 1);
        stepTicks(60, IDLE);
        world.removePlayer(2);

        MatchEnd end = world.results(Outcome.VICTORY, 2_000);

        assertThat(end.players()).hasSize(2);
        assertThat(end.players().get(0).finalStatus()).isEqualTo(FinalStatus.SURVIVED);
        assertThat(end.players().get(0).survivalTimeMillis()).isEqualTo(2_000);
        assertThat(end.players().get(1).clientIndex()).isEqualTo(2);
        assertThat(end.players().get(1).finalStatus()).isEqualTo(FinalStatus.DISCONNECTED);
    }

    @Test
    void sameSeedAndInputsGiveIdenticalMatch() {
        assertThat(playScriptedMatch(42)).isEqualTo(playScriptedMatch(42));
        assertThat(playScriptedMatch(42)).isNotEqualTo(playScriptedMatch(43));
    }

    private static List<Object> playScriptedMatch(long seed) {
        World w = new World(SIMULATION, new ServerConfig.Spawning(SpawnMode.WAVES, 0, 60, 2, 3), RULES, seed,
                WorldListener.NONE);
        w.addPlayer(0, -2, 0);
        w.addPlayer(1, 2, 0);
        InputCommand[] commands = new InputCommand[World.MAX_PLAYERS];
        for (int t = 0; t < 300; t++) {
            int aim = (t * 37) % InputCommand.AIM_STEPS;
            commands[0] = new InputCommand(127, 0, aim, InputCommand.FIRE, 0);
            commands[1] = new InputCommand(0, -127, InputCommand.AIM_STEPS - aim - 1, InputCommand.FIRE, 0);
            w.step(commands);
        }
        List<PlayerState> players = new ArrayList<>();
        List<EnemyState> enemies = new ArrayList<>();
        List<ProjectileState> projectiles = new ArrayList<>();
        List<PickupState> pickups = new ArrayList<>();
        w.collectState(players, enemies, projectiles, pickups);
        return List.of(players, enemies, projectiles, pickups);
    }

    // ------------------------------------------------------------------------------------

    /** Залишає гравцеві лише одну зброю першого рівня — щоб перевіряти її окремо від стартової. */
    private static PlayerEntity onlyWeapon(PlayerEntity player, Weapon weapon) {
        player.upgradeLevels[Upgrade.BOLT.ordinal()] = 0;
        player.upgradeLevels[Upgrade.forWeapon(weapon).ordinal()] = 1;
        return player;
    }

    private int stepUntil(Class<? extends GameEvent> type, int maxTicks) {
        for (int t = 0; t < maxTicks; t++) {
            world.step(IDLE);
            if (world.events().stream().anyMatch(type::isInstance)) {
                return world.tick();
            }
        }
        throw new AssertionError(type.getSimpleName() + " did not happen in " + maxTicks + " ticks");
    }

    private void stepTicks(int ticks, InputCommand[] commands) {
        for (int t = 0; t < ticks; t++) {
            world.step(commands);
        }
    }

    private static void stepTicks(World w, int ticks) {
        for (int t = 0; t < ticks; t++) {
            w.step(IDLE);
        }
    }

    // ------------------------------------------------------------------------------------
    // Карта і сундуки
    // ------------------------------------------------------------------------------------

    private World worldWith(GameMap map) {
        return new World(new ServerConfig.Simulation(30, 2, 1, 20f, "test", 512, 256, 512), map, NO_SPAWNING, RULES, 1,
                listener, false);
    }

    @Test
    void enemiesWalkAroundTheWall() {
        // «Кишеня», відкрита від гравця: навпростець ворог застряг би на її дні назавжди.
        GameMap map = GameMapTest.map(new int[]{5, -6, 2, 12}, new int[]{7, 4, 8, 2}, new int[]{7, -6, 8, 2});
        for (EnemyArchetype type : EnemyArchetype.values()) {
            World w = worldWith(map);
            w.addPlayer(0, 0, 0);
            int enemy = w.enemies().spawn(type, 8, 0, 0);
            float closest = Float.MAX_VALUE;
            for (int t = 0; t < 30 * 40; t++) {
                w.step(IDLE);
                closest = Math.min(closest, (float) Math.hypot(w.enemies().posX[enemy], w.enemies().posY[enemy]));
            }
            assertThat(closest).as("%s reaches the player", type).isLessThan(type.radius + PlayerEntity.RADIUS);
        }
    }

    @Test
    void wallStopsEveryWeaponExceptAura() {
        GameMap map = GameMapTest.map(new int[]{5, -6, 1, 12});
        for (Hero hero : Hero.values()) {
            World w = worldWith(map);
            w.addPlayer(0, hero, 4.5f, 0);
            int enemy = w.enemies().spawn(EnemyArchetype.BRUTE, 6.75f, 0, 0);
            for (int t = 0; t < 60; t++) {
                w.enemies().posX[enemy] = 6.75f; // тримаємо ворога просто за стіною
                w.enemies().posY[enemy] = 0;
                w.step(FIRE_EAST);
            }
            assertThat(w.enemies().hp[enemy]).as("%s does not hit through the wall", hero)
                    .isEqualTo(EnemyArchetype.BRUTE.baseHp);
        }
    }

    @Test
    void enemiesAppearOnlyWhereTheyFit() {
        GameMap dungeon = GameMap.load("dungeon");
        World w = new World(SIMULATION, dungeon, new ServerConfig.Spawning(SpawnMode.WAVES, 0, 400, 4, 2), RULES, 5,
                listener, false);
        w.addPlayer(0, 0, 0);
        for (int t = 0; t < 30 * 40; t++) {
            w.step(IDLE);
            for (int i = 0; i < w.enemies().highWater(); i++) {
                if (w.enemies().alive[i]) {
                    assertThat(dungeon.fits(w.enemies().posX[i], w.enemies().posY[i],
                            w.enemies().type(i).radius - 0.01f)).isTrue();
                }
            }
        }
        assertThat(w.enemies().count()).isGreaterThan(100);
    }

    @Test
    void chestOpensAfterTwoSecondsNearbyAndReturnsWithNewWave() {
        GameMap dungeon = GameMap.load("dungeon");
        World w = new World(SIMULATION, dungeon, new ServerConfig.Spawning(SpawnMode.WAVES, 0, 0, 0, 4), RULES, 5,
                listener, false);
        assertThat(Integer.bitCount(w.chestMask())).isEqualTo(Chests.ACTIVE);
        int spot = Integer.numberOfTrailingZeros(w.chestMask());
        PlayerEntity player = w.addPlayer(0, dungeon.chestX[spot], dungeon.chestY[spot]);

        for (int t = 0; t < 59; t++) {
            w.step(IDLE);
        }
        assertThat(listener.opened).isEmpty();
        w.step(IDLE);

        assertThat(listener.opened).hasSize(1);
        assertThat(listener.opened.getFirst().spot()).isEqualTo(spot);
        assertThat(w.results(Outcome.DEFEAT, 1).chestGold()).isEqualTo(listener.opened.getFirst().gold()).isPositive();
        assertThat(listener.opened.getFirst().bonus()).as("nobody needs healing").isNotEqualTo(ChestBonus.HEAL);
        assertThat(w.chestMask() >> spot & 1).isZero();
        assertThat(player.isAlive()).isTrue();

        for (int t = 0; t < 61; t++) {
            w.step(IDLE);
        }
        assertThat(w.wave()).isEqualTo(2);
        assertThat(Integer.bitCount(w.chestMask())).isEqualTo(Chests.ACTIVE);
        assertThat(w.chestMask() >> spot & 1).as("not under the player's feet").isZero();
        assertThat(listener.chestMask).isEqualTo(w.chestMask());
    }

    @Test
    void openArenaHasNoChests() {
        assertThat(world.chestMask()).isZero();
    }

    private static final class RecordingListener implements WorldListener {
        final List<ChestOpened> opened = new ArrayList<>();
        int chestMask;

        @Override
        public void onChestsChanged(int mask) {
            chestMask = mask;
        }

        @Override
        public void onChestOpened(ChestOpened event) {
            opened.add(event);
        }

        final List<Integer> waves = new ArrayList<>();
        /** {offerId, upgrade1, upgrade2, upgrade3} */
        final List<int[]> offers = new ArrayList<>();
        /** {clientIndex, upgradeId, newLevel} */
        final List<int[]> applied = new ArrayList<>();

        @Override
        public void onWaveStarted(int wave) {
            waves.add(wave);
        }

        @Override
        public void onLevelUpOffer(int clientIndex, int offerId, int[] upgradeIds) {
            offers.add(new int[]{offerId, upgradeIds[0], upgradeIds[1], upgradeIds[2]});
        }

        @Override
        public void onUpgradeApplied(int clientIndex, int upgradeId, int newLevel) {
            applied.add(new int[]{clientIndex, upgradeId, newLevel});
        }
    }
}
