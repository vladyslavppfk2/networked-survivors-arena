package ua.diploma.survivors.server.sim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.message.GameEvent;
import ua.diploma.survivors.protocol.message.GameplayMessages.FinalStatus;
import ua.diploma.survivors.protocol.message.GameplayMessages.MatchEnd;
import ua.diploma.survivors.protocol.message.GameplayMessages.Outcome;
import ua.diploma.survivors.protocol.message.InputCommand;
import ua.diploma.survivors.protocol.message.SnapshotMessage.EnemyState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PickupState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PlayerState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.ProjectileState;
import ua.diploma.survivors.protocol.replication.Quantization;
import ua.diploma.survivors.server.config.ServerConfig;
import ua.diploma.survivors.server.config.ServerConfig.SpawnMode;
import ua.diploma.survivors.server.sim.combat.Weapon;
import ua.diploma.survivors.server.sim.enemy.EnemyArchetype;
import ua.diploma.survivors.server.sim.player.PlayerEntity;
import ua.diploma.survivors.server.sim.progression.Upgrade;

class WorldTest {

    private static final ServerConfig.Simulation SIMULATION =
            new ServerConfig.Simulation(30, 2, 1, 50f, 512, 256, 512);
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
        assertThat(player.hp).isEqualTo(PlayerEntity.BASE_HP);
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

    private static final class RecordingListener implements WorldListener {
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
