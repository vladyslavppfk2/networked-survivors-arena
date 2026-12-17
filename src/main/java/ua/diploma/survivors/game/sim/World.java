package ua.diploma.survivors.game.sim;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import ua.diploma.survivors.game.ServerConfig;
import ua.diploma.survivors.protocol.Gear;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.Loadout;
import ua.diploma.survivors.protocol.Talents;
import ua.diploma.survivors.protocol.message.GameEvent;
import ua.diploma.survivors.protocol.message.GameplayMessages.ChestBonus;
import ua.diploma.survivors.protocol.message.GameplayMessages.ChestOpened;
import ua.diploma.survivors.protocol.message.GameplayMessages.FinalStatus;
import ua.diploma.survivors.protocol.message.GameplayMessages.MatchEnd;
import ua.diploma.survivors.protocol.message.GameplayMessages.Outcome;
import ua.diploma.survivors.protocol.message.GameplayMessages.PlayerResult;
import ua.diploma.survivors.protocol.message.GameplayMessages;
import ua.diploma.survivors.protocol.message.InputCommand;
import ua.diploma.survivors.protocol.message.SnapshotMessage.EnemyState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PickupState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PlayerState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.ProjectileState;
import ua.diploma.survivors.protocol.replication.Quantization;

/**
 * Ігровий світ одного матчу: гравці, вороги, снаряди, кристали і правила, за якими вони взаємодіють.
 *
 * <p>Цей клас навмисно нічого не знає про мережу: на вхід — команди гравців на тік,
 * на вихід — новий стан, список подій для снапшотів і виклики {@link WorldListener} для того,
 * що має дійти надійно. Завдяки цьому симуляцію можна тестувати без сокетів і потоків,
 * просто викликаючи {@link #step} у циклі.
 *
 * <p>Порядок одного тіку бою (GAME_SERVER.md §3):
 * <ol>
 *   <li>хвилі (і повернення загиблих на початку нової);</li>
 *   <li>гравці, що лежать: підйом товаришем або смерть за таймером;</li>
 *   <li>рух гравців і стрільба;</li>
 *   <li>AI ворогів: до найближчого гравця в обхід стін + розштовхування один від одного;</li>
 *   <li>снаряди: рух і влучання;</li>
 *   <li>контактна шкода гравцям;</li>
 *   <li>збирання кристалів досвіду і відкриття сундуків;</li>
 *   <li>спавн нових ворогів.</li>
 * </ol>
 * Порядок важливий: наприклад, снаряди рухаються вже після ворогів, тож куля «бачить» ворога
 * там, де його побачить клієнт у снапшоті цього ж тіку.
 *
 * <p>Випадковість — лише з {@link SplittableRandom} із заданим seed: той самий seed і ті самі
 * команди дають той самий матч. Це робить тести й експерименти відтворюваними.
 */
public final class World {

    public static final int MAX_PLAYERS = 4;

    /** Через скільки секунд слот загиблої сутності можна віддати новій (NETWORK_PROTOCOL.md §5.2). */
    private static final float SLOT_REUSE_DELAY_SECONDS = 2f;
    /** Клітинка сітки ворогів. Порівнянна з розміром ворога: у щільному натовпі в клітинці 1–3 вороги. */
    private static final float GRID_CELL_SIZE = 1f;
    /** Наскільки сильно вороги розштовхуються відносно власної швидкості. */
    private static final float SEPARATION_WEIGHT = 2f;
    private static final float MAX_SPEED_FACTOR = 1.5f;
    /** «Золотий кут» ≈ 137,5°: послідовні кратні рівномірно розходяться по колу. */
    private static final float GOLDEN_ANGLE = 2.3999632f;

    private static final float CONTACT_INVULNERABILITY_SECONDS = 0.5f;
    /** Скільки гравець лежить, чекаючи на допомогу (GAME_SERVER.md §10). */
    private static final float DOWNED_SECONDS = 15f;
    /** Скільки товариш має простояти поруч, щоб підняти. */
    static final float REVIVE_SECONDS = 3f;
    private static final float REVIVE_RADIUS = 1.5f;
    private static final float REVIVE_HP_FRACTION = 0.3f;
    private static final float RESPAWN_HP_FRACTION = 0.5f;
    private static final float REVIVE_INVULNERABILITY_SECONDS = 2f;
    private static final int HEAL_AMOUNT = 30;
    private static final int MAX_HP_BONUS_HEAL = 20;

    /** Скільки здоров'я повертає «Серце дракона» на початку хвилі. */
    static final float DRAGON_HEART_HEAL = 0.25f;
    /** У скільки разів швидше піднімає товариш із «Хрестом медика». */
    static final int MEDIC_REVIVE_SPEED = 2;
    /** Радіус «Бойового кличу» з дерева прокачки, м. */
    static final float RALLY_RADIUS = 5f;
    /** Скільки гравець невразливий після «Другого дихання». */
    private static final float SECOND_WIND_INVULNERABILITY_SECONDS = 2f;
    /** Множник «важкого удару»: зараз застосовується до пострілу, який саме відбувається. */
    private float blowBoost = 1f;
    /** Кут між стрілами, що вилітають разом. */
    private static final float VOLLEY_SPREAD = (float) Math.toRadians(8);

    private static final float FLOW_REBUILD_SECONDS = 0.2f;
    /** Далі за це не перевіряємо, чи видно гравця напряму: обхід стін підкаже не гірше. */
    private static final float DIRECT_CHASE_DISTANCE = 20f;
    /** Скільки разів шукаємо вільне місце для ворога, перш ніж відкласти спавн до наступного тіку. */
    private static final int SPAWN_ATTEMPTS = 8;

    private static final int CHEST_GOLD_BASE = 20;
    private static final int CHEST_GOLD_PER_WAVE = 5;
    private static final float CHEST_HEAL_FRACTION = 0.4f;
    private static final float FURY_SECONDS = 15f;
    private static final float FURY_DAMAGE = 1.5f;

    private static final float SPAWN_DISTANCE_MIN = 16f;
    private static final float SPAWN_DISTANCE_MAX = 20f;
    private static final float PICKUP_LIFETIME_SECONDS = 60f;
    /** Промінь лазера перевіряється відрізками такої довжини — щоб запит до сітки лишався малим. */
    private static final float HITSCAN_CHUNK = 2f;
    private static final float HITSCAN_RADIUS = 0.05f;
    /**
     * Наскільки далеко в минуле дозволено «відкотити» світ для пострілу (NETWORK_SYNCHRONIZATION.md §6).
     * Більше — і гравцям з малим пінгом стає прикро: їх «наздоганяють» постріли з екрана, якого
     * вже давно немає. Клієнт із пінгом понад межу отримує компенсацію лише частково.
     */
    private static final float MAX_REWIND_SECONDS = 0.2f;

    private final int tickRate;
    private final float dt;
    private final GameMap map;
    private final ServerConfig.MatchRules rules;
    private final ServerConfig.Spawning spawning;
    private final WaveDirector waves;
    private final SplittableRandom random;
    private final WorldListener listener;

    private final PlayerEntity[] players = new PlayerEntity[MAX_PLAYERS];
    /** Персонажі тих, хто вийшов: статистика потрібна для MATCH_END, а при поверненні — сам персонаж. */
    private final PlayerEntity[] departed = new PlayerEntity[MAX_PLAYERS];
    private final EnemyStore enemies;
    private final ProjectileStore projectiles;
    private final PickupStore pickups;
    private final SpatialGrid enemyGrid;
    /** Обхід стін; {@code null}, якщо на карті їх немає. */
    private final FlowField flow;
    private final int flowRebuildTicks;
    private final Chests chests;
    /** Буфер для результатів запиту до сітки — один на весь світ, щоб не алокувати щоразу. */
    private final int[] nearby = new int[512];
    /** Який тік бачив кожен гравець, коли надсилав останню команду; 0 — ще нічого не бачив. */
    private final int[] viewTicks = new int[MAX_PLAYERS];
    /** Так само один на світ: сюди {@link GameMap#move} і {@link FlowField#target} пишуть точку. */
    private final float[] point = new float[2];
    private final List<GameEvent> events = new ArrayList<>();

    /** Історія позицій ворогів для lag compensation; {@code null}, якщо її вимкнено. */
    private final PositionHistory history;
    private final int maxRewindTicks;
    private long compensatedShots;

    private int tick;
    /** Скільки тіків триває бій (без очікування і відліку). */
    private int runningTicks;
    private int nextOfferId = 1;
    private int totalSpawned;
    private int totalKilled;
    /** Золото із сундуків — спільне на всю команду. */
    private int chestGold;
    /** До цього тіку вся команда б'є сильніше (бонус сундука). */
    private int furyUntilTick;

    public World(ServerConfig.Simulation simulation, ServerConfig.Spawning spawning, ServerConfig.MatchRules rules,
                 long seed, WorldListener listener) {
        this(simulation, spawning, rules, seed, listener, false);
    }

    /**
     * @param lagCompensation перевіряти постріли лазера по тому стану світу, який бачив стрілець
     */
    public World(ServerConfig.Simulation simulation, ServerConfig.Spawning spawning, ServerConfig.MatchRules rules,
                 long seed, WorldListener listener, boolean lagCompensation) {
        this(simulation, GameMap.open(simulation.arenaHalfSize()), spawning, rules, seed, listener, lagCompensation);
    }

    public World(ServerConfig.Simulation simulation, GameMap map, ServerConfig.Spawning spawning,
                 ServerConfig.MatchRules rules, long seed, WorldListener listener, boolean lagCompensation) {
        this.tickRate = simulation.tickRate();
        this.dt = simulation.tickSeconds();
        this.map = map;
        this.rules = rules;
        this.spawning = spawning;
        this.waves = new WaveDirector(spawning, tickRate);
        this.random = new SplittableRandom(seed);
        this.listener = listener;
        int reuseDelay = Math.round(SLOT_REUSE_DELAY_SECONDS * tickRate);
        this.enemies = new EnemyStore(simulation.enemyCapacity(), reuseDelay);
        this.projectiles = new ProjectileStore(simulation.projectileCapacity(), reuseDelay);
        this.pickups = new PickupStore(simulation.pickupCapacity(), reuseDelay);
        this.enemyGrid = new SpatialGrid(map.halfSize, GRID_CELL_SIZE, simulation.enemyCapacity());
        this.flow = map.hasWalls() ? new FlowField(map) : null;
        this.flowRebuildTicks = Math.max(1, Math.round(FLOW_REBUILD_SECONDS * tickRate));
        this.chests = new Chests(map);
        this.chests.refill(players, random);
        this.maxRewindTicks = Math.round(MAX_REWIND_SECONDS * tickRate);
        this.history = lagCompensation ? new PositionHistory(maxRewindTicks + 2, simulation.enemyCapacity()) : null;
    }

    // ------------------------------------------------------------------------------------
    // Гравці
    // ------------------------------------------------------------------------------------

    public PlayerEntity addPlayer(int slot, float x, float y) {
        return addPlayer(slot, Hero.DEFAULT, x, y);
    }

    public PlayerEntity addPlayer(int slot, Hero hero, float x, float y) {
        return addPlayer(slot, Loadout.basic(hero), x, y);
    }

    /**
     * Додає гравця. Якщо він уже грав у цьому матчі й вийшов — повертає йому того самого персонажа
     * з усіма апгрейдами (і тим самим героєм та спорядженням: серед матчу їх не змінюють).
     */
    public PlayerEntity addPlayer(int slot, Loadout loadout, float x, float y) {
        if (departed[slot] != null) {
            players[slot] = departed[slot];
            departed[slot] = null;
        } else if (players[slot] == null) {
            players[slot] = new PlayerEntity(slot, loadout, x, y);
        }
        return players[slot];
    }

    public void removePlayer(int slot) {
        if (players[slot] != null) {
            departed[slot] = players[slot];
            players[slot] = null;
        }
    }

    public PlayerEntity player(int slot) {
        return players[slot];
    }

    // ------------------------------------------------------------------------------------
    // Тік
    // ------------------------------------------------------------------------------------

    /** Тік без гри (очікування, відлік, екран результатів): час іде, але світ стоїть. */
    public void idle() {
        tick++;
        events.clear();
    }

    /** Тік бою без lag compensation (тести, симуляції без мережі). */
    public void step(InputCommand[] commands) {
        step(commands, null);
    }

    /**
     * Просуває бій на один тік.
     *
     * @param commands  команда для кожного слота гравця; для порожніх слотів значення ігнорується
     * @param viewTicks для кожного слота — тік світу, який гравець бачив, створюючи команду
     *                  (для lag compensation); {@code null} — компенсації немає
     */
    public void step(InputCommand[] commands, int[] viewTicks) {
        tick++;
        runningTicks++;
        events.clear();

        if (waves.update(runningTicks)) {
            listener.onWaveStarted(waves.wave());
            respawnFallenPlayers();
            healAtWaveStart();
            if (chests.refill(players, random)) {
                listener.onChestsChanged(chests.mask());
            }
        }
        updateDownedPlayers();
        // Сітку будуємо до ходу гравців: лазер і аура б'ють одразу, і мають бачити також
        // ворогів, що з'явились наприкінці минулого тіку.
        enemyGrid.rebuild(enemies.highWater(), enemies.posX, enemies.posY, enemies.alive);
        for (PlayerEntity player : players) {
            if (player != null) {
                InputCommand command = commands[player.clientIndex];
                int viewTick = viewTicks == null ? tick : viewTicks[player.clientIndex];
                this.viewTicks[player.clientIndex] = viewTick;
                actPlayer(player, command == null ? InputCommand.IDLE : command, viewTick);
            }
        }

        if (flow != null && runningTicks % flowRebuildTicks == 1 % flowRebuildTicks) {
            flow.rebuild(players);
        }
        moveEnemies();
        // Вороги посунулись — сітку будуємо заново, інакше кулі й дотики перевірялись би
        // по позиціях з минулого тіку.
        enemyGrid.rebuild(enemies.highWater(), enemies.posX, enemies.posY, enemies.alive);
        moveProjectiles();
        applyContactDamage();
        collectPickups();
        openChests();
        spawnEnemies();
        if (history != null) {
            // Записуємо кінцевий стан тіку — саме його клієнт побачить у снапшоті з цим тіком.
            history.record(tick, enemies);
        }

        for (PlayerEntity player : players) {
            if (player != null && player.state != PlayerState.STATE_DEAD) {
                player.survivalTicks++;
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // Життя і смерть гравців
    // ------------------------------------------------------------------------------------

    /**
     * Той, хто лежить, або встає (якщо поруч достатньо довго стоїть живий товариш), або,
     * коли час вийшов, вибуває до наступної хвилі. Прогрес підйому не обнуляється миттєво,
     * якщо товариш на секунду відійшов від ворога, — він повільно спадає.
     */
    private void updateDownedPlayers() {
        // Прогрес рахуємо в половинках тіку: так «на 50 % швидше» лишається цілим числом.
        int reviveTicks = 2 * seconds(REVIVE_SECONDS);
        for (PlayerEntity player : players) {
            if (player == null || player.state != PlayerState.STATE_DOWNED) {
                continue;
            }
            int help = helpFromAllies(player);
            if (help > 0) {
                player.reviveProgressTicks += help;
            } else if (player.reviveProgressTicks > 0) {
                player.reviveProgressTicks = Math.max(0, player.reviveProgressTicks - 2);
            }
            if (player.reviveProgressTicks >= reviveTicks) {
                revive(player, REVIVE_HP_FRACTION);
            } else if (tick >= player.downedUntilTick) {
                player.state = PlayerState.STATE_DEAD;
                player.reviveProgressTicks = 0;
                events.add(new GameEvent.PlayerDied(player.clientIndex));
            }
        }
    }

    /** На скільки половинок тіку просувається підйом: 0 — поруч нікого, 2 — звичайна допомога. */
    private int helpFromAllies(PlayerEntity downed) {
        int help = 0;
        for (PlayerEntity other : players) {
            if (other != null && other != downed && other.isAlive()) {
                float dx = other.posX - downed.posX;
                float dy = other.posY - downed.posY;
                if (dx * dx + dy * dy <= REVIVE_RADIUS * REVIVE_RADIUS) {
                    float speed = (other.wears(Gear.MEDIC_AMULET) ? MEDIC_REVIVE_SPEED : 1) * (1 + other.talent(Talents.Effect.REVIVE));
                    help = Math.max(help, Math.round(2 * speed));
                }
            }
        }
        return help;
    }

    /** На початку хвилі загиблі повертаються поруч із кимось живим. */
    private void respawnFallenPlayers() {
        for (PlayerEntity player : players) {
            if (player == null || player.state != PlayerState.STATE_DEAD) {
                continue;
            }
            PlayerEntity anchor = randomPlayer(true);
            if (anchor == null) {
                return; // живих немає — матч і так от-от закінчиться поразкою
            }
            float x = clampToArena(anchor.posX + (random.nextBoolean() ? 1.5f : -1.5f));
            // Поруч може бути стіна. Місце, де стоїть товариш, вільне завжди: гравці один одному не заважають.
            boolean free = map.clearPath(anchor.posX, anchor.posY, x, anchor.posY, PlayerEntity.RADIUS)
                    && map.fits(x, anchor.posY, PlayerEntity.RADIUS);
            player.posX = free ? x : anchor.posX;
            player.posY = anchor.posY;
            revive(player, RESPAWN_HP_FRACTION);
        }
    }

    private void healAtWaveStart() {
        for (PlayerEntity player : players) {
            if (player == null) {
                continue;
            }
            player.secondWindReady = true;
            float fraction = (player.wears(Gear.DRAGON_HEART) ? DRAGON_HEART_HEAL : 0f) + player.talent(Talents.Effect.WAVE_HEAL);
            if (player.isAlive() && fraction > 0) {
                heal(player, fraction);
            }
        }
    }

    private static void heal(PlayerEntity player, float maxHpFraction) {
        player.hp = Math.min(player.maxHp(), player.hp + Math.round(player.maxHp() * maxHpFraction));
    }

    private void revive(PlayerEntity player, float hpFraction) {
        player.state = PlayerState.STATE_ALIVE;
        player.hp = Math.max(1, Math.round(player.maxHp() * hpFraction));
        player.reviveProgressTicks = 0;
        player.invulnerableUntilTick = tick + seconds(REVIVE_INVULNERABILITY_SECONDS);
        events.add(new GameEvent.PlayerRevived(player.clientIndex));
    }

    /** Поразка: у матчі є гравці, але жоден не стоїть на ногах — піднімати нікому. */
    public boolean isWiped() {
        boolean anyone = false;
        for (PlayerEntity player : players) {
            if (player != null) {
                anyone = true;
                if (player.isAlive()) {
                    return false;
                }
            }
        }
        return anyone;
    }

    // ------------------------------------------------------------------------------------
    // Рух і зброя гравця
    // ------------------------------------------------------------------------------------

    private void actPlayer(PlayerEntity player, InputCommand command, int viewTick) {
        if (!player.isAlive()) {
            // Той, хто лежить, не ходить і не стріляє. Команди все одно «з'їдаються» буфером —
            // інакше після підйому гравець виконав би все, що натискав, поки лежав.
            player.velX = 0;
            player.velY = 0;
            return;
        }
        PlayerMovement.step(player, command, dt, map);

        for (Weapon weapon : Weapon.values()) {
            int level = player.weaponLevel(weapon);
            if (level == 0 || tick < player.nextFireTick[weapon.ordinal()]) {
                continue;
            }
            if (weapon.manual() && !command.pressed(InputCommand.FIRE)) {
                continue;
            }
            int every = Math.round(player.talent(Talents.Effect.HEAVY_BLOW));
            boolean heavy = weapon.manual() && every > 0 && (player.mainAttacks + 1) % every == 0;
            blowBoost = heavy ? 2f : 1f;
            boolean fired = switch (weapon.kind) {
                case AIMED_PROJECTILE -> shoot(player, weapon, level, command.aimAngle());
                case HITSCAN -> fireLaser(player, weapon, level, command.aimAngle(), viewTick);
                case MELEE -> swing(player, weapon, level, command.aimAngle(), viewTick);
                case NOVA -> fireNova(player, weapon, level);
                case AURA -> pulseAura(player, weapon, level);
            };
            blowBoost = 1f;
            if (fired && weapon.manual()) {
                player.mainAttacks++;
            }
            if (fired) {
                int cooldown = Math.max(1, Math.round(player.weaponStats(weapon).cooldownSeconds()
                        * player.cooldownFactor() * tickRate));
                player.nextFireTick[weapon.ordinal()] = tick + cooldown;
            }
        }
    }

    private boolean shoot(PlayerEntity player, Weapon weapon, int level, int aimAngle) {
        WeaponStats stats = player.weaponStats(weapon);
        float damage = stats.damageAt(level, might(player));
        boolean fired = false;
        for (int k = 0; k < stats.shots(); k++) {
            // Кілька стріл летять віялом, симетрично до прицілу.
            float angle = InputCommand.aimToRadians(aimAngle) + (k - (stats.shots() - 1) / 2f) * VOLLEY_SPREAD;
            // Снаряд з'являється на краю «тіла» гравця, а не в центрі — так виглядає природніше.
            float x = player.posX + (float) Math.cos(angle) * PlayerEntity.RADIUS;
            float y = player.posY + (float) Math.sin(angle) * PlayerEntity.RADIUS;
            fired |= spawnProjectile(weapon, level, damage, player, x, y, angle) >= 0;
        }
        return fired;
    }

    /**
     * Запускає снаряд і повідомляє про це подією (її отримають клієнти в режимі {@code projectiles: events}).
     *
     * <p>Старт і напрямок одразу «прив'язуємо» до того, що вміщує подія: точка — до сітки 1/64 м,
     * напрямок — до 4096 кроків. Різниця непомітна (менше сантиметра і 0,09°), зате клієнт
     * починає вести снаряд з <i>точно</i> тієї ж точки, що й сервер, і траєкторії не розходяться.
     * Прив'язка діє в усіх режимах, щоб експерименти порівнювали однакову гру.
     */
    private int spawnProjectile(Weapon weapon, int level, float damage, PlayerEntity owner, float x, float y,
                                float angle) {
        int direction = Quantization.quantizeAngle(angle, InputCommand.AIM_BITS);
        float snappedAngle = Quantization.dequantizeAngle(direction, InputCommand.AIM_BITS);
        float originX = Quantization.snapPosition(x);
        float originY = Quantization.snapPosition(y);
        WeaponStats stats = owner.weaponStats(weapon);
        int slot = projectiles.spawn(weapon, stats.reach(), stats.pierceAt(level), damage, owner.clientIndex, originX, originY, snappedAngle,
                tick, tickRate);
        if (slot >= 0) {
            // Снаряд ще встигне пролетіти один крок у цьому ж тіці, тож «у точці origin» він був
            // наприкінці попереднього: позиція(t) = origin + напрямок × швидкість × dt × (t − (tick − 1)).
            events.add(new GameEvent.ProjectileSpawned(slot, projectiles.generation(slot), weapon.projectileArchetype,
                    originX, originY, direction, tick - 1, owner.clientIndex));
        }
        return slot;
    }

    private void removeProjectile(int slot, int reason) {
        projectiles.remove(slot, tick);
        events.add(new GameEvent.ProjectileDespawned(slot, reason));
    }

    /**
     * Лазер влучає миттєво в першого ворога на промені.
     *
     * <p>Гравець бачив ворогів із запізненням (RTT + інтерполяція), тож без компенсації лазер
     * «маже» по рухомих цілях тим сильніше, чим більший пінг. З увімкненою lag compensation
     * промінь перевіряється по позиціях ворогів на тік {@code viewTick}, який бачив стрілець
     * (але не далі за {@link #MAX_REWIND_SECONDS} у минуле), а шкоди зазнає поточний ворог —
     * якщо він ще живий і це той самий ворог (те саме покоління слота).
     *
     * <p>Промінь, що пробиває, б'є всіх до стіни.
     */
    private boolean fireLaser(PlayerEntity player, Weapon weapon, int level, int aimAngle, int viewTick) {
        float angle = InputCommand.aimToRadians(aimAngle);
        float dirX = (float) Math.cos(angle);
        float dirY = (float) Math.sin(angle);
        WeaponStats stats = player.weaponStats(weapon);
        float damage = stats.damageAt(level, might(player));
        float reach = map.raycast(player.posX, player.posY, dirX, dirY, stats.reach());
        int rewindTick = rewindTick(viewTick);
        if (stats.pierceAt(level) > 1) {
            if (rewindTick >= 0) {
                compensatedShots++;
            }
            burnThrough(player, weapon, damage, dirX, dirY, reach, rewindTick);
            events.add(new GameEvent.Hitscan(player.clientIndex, aimAngle, reach));
            return true;
        }
        if (rewindTick >= 0) {
            compensatedShots++;
            float beam = fireLaserInPast(player, weapon, damage, dirX, dirY, reach, rewindTick);
            events.add(new GameEvent.Hitscan(player.clientIndex, aimAngle, beam));
            return true;
        }
        float beam = reach;
        for (float start = 0; start < reach; start += HITSCAN_CHUNK) {
            float length = Math.min(HITSCAN_CHUNK, reach - start);
            float x0 = player.posX + dirX * start;
            float y0 = player.posY + dirY * start;
            int victim = firstEnemyOnSegment(x0, y0, dirX, dirY, length, HITSCAN_RADIUS, -1);
            if (victim >= 0) {
                float along = (enemies.posX[victim] - x0) * dirX + (enemies.posY[victim] - y0) * dirY;
                beam = start + Math.max(0f, along - enemies.type(victim).radius);
                damageEnemy(victim, damage, weapon.critChance, player);
                break;
            }
        }
        events.add(new GameEvent.Hitscan(player.clientIndex, aimAngle, beam));
        return true;
    }

    /**
     * На який тік відкотити світ для пострілу, або −1, якщо відкочувати не треба: компенсацію
     * вимкнено, клієнт ще не бачив жодного снапшота, або він і так бачить поточний стан.
     */
    private int rewindTick(int viewTick) {
        if (history == null || viewTick <= 0) {
            return -1;
        }
        // Поточні позиції ворогів (до їхнього руху в цьому тіці) — це кінець тіку tick − 1.
        int newest = tick - 1;
        if (viewTick >= newest) {
            return -1;
        }
        int target = Math.max(viewTick, newest - maxRewindTicks);
        return history.has(target) ? target : -1;
    }

    /**
     * Промінь по минулих позиціях. Сітка побудована для поточних позицій, тож тут — простий
     * перебір; лазер стріляє раз на 0,6 с, і навіть 1000 ворогів — це мікросекунди.
     */
    private float fireLaserInPast(PlayerEntity player, Weapon weapon, float damage, float dirX, float dirY,
                                  float reach, int rewindTick) {
        int best = -1;
        float bestAlong = Float.MAX_VALUE;
        for (int j = 0; j < history.count(rewindTick); j++) {
            int generation = history.generation(rewindTick, j);
            if (generation == PositionHistory.EMPTY || !enemies.alive[j] || enemies.generation(j) != generation) {
                continue; // тоді тут нікого не було, або той ворог уже загинув і слот зайняв інший
            }
            float cx = history.posX(rewindTick, j) - player.posX;
            float cy = history.posY(rewindTick, j) - player.posY;
            float along = Math.max(0f, Math.min(reach, cx * dirX + cy * dirY));
            float ex = cx - dirX * along;
            float ey = cy - dirY * along;
            float hitDistance = HITSCAN_RADIUS + enemies.type(j).radius;
            if (ex * ex + ey * ey <= hitDistance * hitDistance && along < bestAlong) {
                bestAlong = along;
                best = j;
            }
        }
        if (best < 0) {
            return reach;
        }
        float beam = Math.max(0f, bestAlong - enemies.type(best).radius);
        damageEnemy(best, damage, weapon.critChance, player);
        return beam;
    }

    /** Шкода кожному ворогу на промені. @param rewindTick на який тік дивитися; −1 — на поточні позиції */
    private void burnThrough(PlayerEntity player, Weapon weapon, float damage, float dirX, float dirY,
                             float reach, int rewindTick) {
        int count = rewindTick >= 0 ? history.count(rewindTick) : enemies.highWater();
        for (int j = 0; j < count; j++) {
            if (!enemies.alive[j] || rewindTick >= 0 && history.generation(rewindTick, j) != enemies.generation(j)) {
                continue;
            }
            float cx = (rewindTick >= 0 ? history.posX(rewindTick, j) : enemies.posX[j]) - player.posX;
            float cy = (rewindTick >= 0 ? history.posY(rewindTick, j) : enemies.posY[j]) - player.posY;
            float along = Math.max(0f, Math.min(reach, cx * dirX + cy * dirY));
            float ex = cx - dirX * along;
            float ey = cy - dirY * along;
            float hitDistance = HITSCAN_RADIUS + enemies.type(j).radius;
            if (ex * ex + ey * ey <= hitDistance * hitDistance) {
                damageEnemy(j, damage, weapon.critChance, player);
            }
        }
    }

    /**
     * Змах мечем: шкода всім ворогам у дузі перед гравцем і відкидання від нього.
     *
     * <p>Як і лазер, меч б'є миттєво, тому з увімкненою lag compensation дугу перевіряємо по
     * позиціях, які бачив гравець. Відкидаємо ж від місця, де ворог є зараз.
     */
    private boolean swing(PlayerEntity player, Weapon weapon, int level, int aimAngle, int viewTick) {
        WeaponStats stats = player.weaponStats(weapon);
        float damage = stats.damageAt(level, might(player));
        float aim = InputCommand.aimToRadians(aimAngle);
        int rewindTick = rewindTick(viewTick);
        if (rewindTick >= 0) {
            compensatedShots++;
            for (int j = 0; j < history.count(rewindTick); j++) {
                int generation = history.generation(rewindTick, j);
                if (generation != PositionHistory.EMPTY && enemies.alive[j] && enemies.generation(j) == generation
                        && insideArc(player, aim, stats, history.posX(rewindTick, j),
                                history.posY(rewindTick, j), enemies.type(j).radius)
                        && !behindWall(player, j)) {
                    strike(player, weapon, stats, damage, j);
                }
            }
        } else {
            int n = enemyGrid.query(player.posX, player.posY, stats.reach() + EnemyArchetype.MAX_RADIUS, nearby);
            for (int k = 0; k < n; k++) {
                int j = nearby[k];
                if (enemies.alive[j] && insideArc(player, aim, stats, enemies.posX[j], enemies.posY[j],
                        enemies.type(j).radius) && !behindWall(player, j)) {
                    strike(player, weapon, stats, damage, j);
                }
            }
        }
        events.add(new GameEvent.MeleeSwing(player.clientIndex, aimAngle));
        return true;
    }

    /** Чи зачіпає дуга коло ворога. Досить, щоб вона торкнулася краю, а не центру. */
    private static boolean insideArc(PlayerEntity player, float aim, WeaponStats stats, float x, float y, float radius) {
        float dx = x - player.posX;
        float dy = y - player.posY;
        float distance = (float) Math.sqrt(dx * dx + dy * dy);
        if (distance > stats.reach() + radius) {
            return false;
        }
        if (distance <= radius) {
            return true; // ворог стоїть просто на гравцеві: напрямок тут уже нічого не означає
        }
        double off = Math.abs(Math.IEEEremainder(Math.atan2(dy, dx) - aim, 2 * Math.PI));
        return off <= stats.halfArc() + Math.asin(radius / distance);
    }

    /** Меч не б'є крізь стіну. */
    private boolean behindWall(PlayerEntity player, int enemy) {
        float dx = enemies.posX[enemy] - player.posX;
        float dy = enemies.posY[enemy] - player.posY;
        float distance = (float) Math.sqrt(dx * dx + dy * dy);
        return distance > 1e-3f
                && map.raycast(player.posX, player.posY, dx / distance, dy / distance, distance) < distance;
    }

    private void strike(PlayerEntity player, Weapon weapon, WeaponStats stats, float damage, int enemy) {
        float dx = enemies.posX[enemy] - player.posX;
        float dy = enemies.posY[enemy] - player.posY;
        float distance = (float) Math.sqrt(dx * dx + dy * dy);
        if (distance > 1e-3f) {
            float push = stats.knockback()
                    * Math.min(1f, EnemyArchetype.GRUNT.radius / enemies.type(enemy).radius);
            // Присвоюємо, а не додаємо: два лицарі разом не повинні викидати ворога за екран.
            enemies.knockX[enemy] = dx / distance * push;
            enemies.knockY[enemy] = dy / distance * push;
        }
        damageEnemy(enemy, damage, weapon.critChance, player);
    }

    /** Кільце снарядів навколо гравця. Кільце щоразу трохи повертається, щоб не бити в ті самі «щілини». */
    private boolean fireNova(PlayerEntity player, Weapon weapon, int level) {
        int count = weapon.novaCount(level);
        float base = tick * 0.37f;
        float damage = player.weaponStats(weapon).damageAt(level, might(player));
        for (int k = 0; k < count; k++) {
            float angle = base + (float) (2 * Math.PI * k / count);
            spawnProjectile(weapon, level, damage, player, player.posX, player.posY, angle);
        }
        return true;
    }

    /** Аура б'є всіх ворогів у радіусі. Снарядів немає — лише шкода й події HIT. */
    private boolean pulseAura(PlayerEntity player, Weapon weapon, int level) {
        float radius = weapon.auraRadius(level);
        float damage = player.weaponStats(weapon).damageAt(level, might(player));
        int n = enemyGrid.query(player.posX, player.posY, radius + EnemyArchetype.MAX_RADIUS, nearby);
        for (int k = 0; k < n; k++) {
            int j = nearby[k];
            if (!enemies.alive[j]) {
                continue;
            }
            float dx = enemies.posX[j] - player.posX;
            float dy = enemies.posY[j] - player.posY;
            float reach = radius + enemies.type(j).radius;
            if (dx * dx + dy * dy <= reach * reach) {
                damageEnemy(j, damage, weapon.critChance, player);
            }
        }
        return true;
    }

    private float might(PlayerEntity player) {
        return player.might() * (tick < furyUntilTick ? FURY_DAMAGE : 1f) * rally(player) * blowBoost;
    }

    /** «Бойовий клич»: найсильніший із тих, хто поруч і має цей вузол, — бонуси не складаються. */
    private float rally(PlayerEntity player) {
        float best = 0;
        for (PlayerEntity other : players) {
            if (other != null && other.isAlive() && other.talent(Talents.Effect.RALLY) > best) {
                float dx = other.posX - player.posX;
                float dy = other.posY - player.posY;
                if (dx * dx + dy * dy <= RALLY_RADIUS * RALLY_RADIUS) {
                    best = other.talent(Talents.Effect.RALLY);
                }
            }
        }
        return 1 + best;
    }

    private void damageEnemy(int enemy, float baseDamage, float critChance, PlayerEntity owner) {
        if (owner != null) {
            critChance += owner.talent(Talents.Effect.CRIT);
        }
        boolean crit = critChance > 0 && random.nextDouble() < critChance;
        float damage = baseDamage * (crit ? Weapon.CRIT_MULTIPLIER : 1f);
        float dealt = Math.min(damage, enemies.hp[enemy]);
        enemies.hp[enemy] -= damage;
        if (owner != null) {
            owner.damageDealt += Math.round(dealt);
        }
        events.add(new GameEvent.Hit(false, enemy, Math.round(damage), crit));
        if (enemies.hp[enemy] <= 0) {
            EnemyArchetype type = enemies.type(enemy);
            float x = enemies.posX[enemy];
            float y = enemies.posY[enemy];
            enemies.kill(enemy, tick);
            totalKilled++;
            int killer = owner == null ? 0 : owner.clientIndex;
            events.add(new GameEvent.EnemyKilled(enemy, killer));
            if (owner != null) {
                owner.kills++;
            }
            pickups.spawn(x, y, type.experience, tick, seconds(PICKUP_LIFETIME_SECONDS));
        }
    }

    // ------------------------------------------------------------------------------------
    // Вороги і снаряди
    // ------------------------------------------------------------------------------------

    /**
     * Найпростіший AI для натовпу (GAME_SERVER.md §6): кожен ворог іде до найближчого живого
     * гравця (якщо між ними стіна — в обхід, див. {@link FlowField}) і відштовхується від сусідів, з якими перекривається. Без розштовхування вороги
     * за кілька секунд злиплися б в одну точку.
     */
    private void moveEnemies() {
        for (int i = 0; i < enemies.highWater(); i++) {
            if (!enemies.alive[i]) {
                continue;
            }
            EnemyArchetype type = enemies.type(i);
            float x = enemies.posX[i];
            float y = enemies.posY[i];

            float vx = 0;
            float vy = 0;
            PlayerEntity target = nearestAlivePlayer(x, y);
            if (target != null) {
                float dx = target.posX - x;
                float dy = target.posY - y;
                float distance = (float) Math.sqrt(dx * dx + dy * dy);
                // Вже впритул — далі не пхаємось, інакше ворог тремтів би на місці.
                if (distance > type.radius + PlayerEntity.RADIUS * 0.5f) {
                    if (flow != null && (distance > DIRECT_CHASE_DISTANCE
                            || !map.clearPath(x, y, target.posX, target.posY, type.radius))
                            && flow.target(x, y, point)) {
                        dx = point[0] - x;
                        dy = point[1] - y;
                        distance = Math.max(1e-3f, (float) Math.sqrt(dx * dx + dy * dy));
                    }
                    vx = dx / distance * type.speed;
                    vy = dy / distance * type.speed;
                }
            }

            float pushX = 0;
            float pushY = 0;
            int n = enemyGrid.query(x, y, type.radius + EnemyArchetype.MAX_RADIUS, nearby);
            for (int k = 0; k < n; k++) {
                int j = nearby[k];
                if (j == i || !enemies.alive[j]) {
                    continue;
                }
                float minDistance = type.radius + enemies.type(j).radius;
                float dx = x - enemies.posX[j];
                float dy = y - enemies.posY[j];
                float d2 = dx * dx + dy * dy;
                if (d2 >= minDistance * minDistance) {
                    continue;
                }
                if (d2 < 1e-8f) {
                    // Двоє точно в одній точці (наприклад, щойно заспавнились) — напрям «від сусіда»
                    // невизначений. Розводимо пару в напрямку, що залежить від її індексів:
                    // так світ лишається детермінованим, а різні пари розходяться в різні боки
                    // (якби всі розходились по одній осі, натовп вишикувався б у лінію і застряг).
                    // Для пари (j, i) напрямок рівно протилежний — сили симетричні.
                    float angle = GOLDEN_ANGLE * (i + j);
                    float sign = i < j ? 1f : -1f;
                    pushX += sign * (float) Math.cos(angle);
                    pushY += sign * (float) Math.sin(angle);
                    continue;
                }
                float d = (float) Math.sqrt(d2);
                float overlap = (minDistance - d) / minDistance;
                pushX += dx / d * overlap;
                pushY += dy / d * overlap;
            }
            vx += pushX * type.speed * SEPARATION_WEIGHT;
            vy += pushY * type.speed * SEPARATION_WEIGHT;

            // Розштовхування не повинно розганяти ворога понад міру.
            float maxSpeed = type.speed * MAX_SPEED_FACTOR;
            float speed2 = vx * vx + vy * vy;
            if (speed2 > maxSpeed * maxSpeed) {
                float scale = maxSpeed / (float) Math.sqrt(speed2);
                vx *= scale;
                vy *= scale;
            }

            enemies.velX[i] = vx;
            enemies.velY[i] = vy;
            // І розштовхування, і удар меча можуть штовхати просто в стіну — туди не пускає карта.
            map.move(x, y, x + vx * dt + enemies.knockX[i], y + vy * dt + enemies.knockY[i], type.radius, point);
            enemies.posX[i] = point[0];
            enemies.posY[i] = point[1];
            enemies.knockX[i] = 0;
            enemies.knockY[i] = 0;
            if (speed2 > 1e-4f) {
                enemies.heading[i] = (float) Math.atan2(vy, vx);
            }
        }
    }

    private PlayerEntity nearestAlivePlayer(float x, float y) {
        PlayerEntity best = null;
        float bestDistance = Float.MAX_VALUE;
        for (PlayerEntity player : players) {
            if (player == null || !player.isAlive()) {
                continue;
            }
            float dx = player.posX - x;
            float dy = player.posY - y;
            float d2 = dx * dx + dy * dy;
            if (d2 < bestDistance) {
                bestDistance = d2;
                best = player;
            }
        }
        return best;
    }

    private void moveProjectiles() {
        for (int i = 0; i < projectiles.highWater(); i++) {
            if (!projectiles.alive[i]) {
                continue;
            }
            if (tick >= projectiles.expireTick[i]) {
                removeProjectile(i, GameEvent.ProjectileDespawned.EXPIRED);
                continue;
            }
            Weapon weapon = Weapon.byProjectileArchetype(projectiles.archetype[i]);
            float stepLength = weapon.projectileSpeed * dt;
            float x0 = projectiles.posX[i];
            float y0 = projectiles.posY[i];
            float dirX = projectiles.dirX[i];
            float dirY = projectiles.dirY[i];

            float free = map.raycast(x0, y0, dirX, dirY, stepLength);
            int victim = firstEnemyOnSegment(x0, y0, dirX, dirY, free, weapon.projectileRadius, i);
            if (victim >= 0) {
                damageEnemy(victim, projectiles.damage[i], weapon.critChance, players[projectiles.owner[i]]);
                if (!projectiles.hit(i, victim)) {
                    removeProjectile(i, GameEvent.ProjectileDespawned.HIT);
                    continue;
                }
            }
            if (free < stepLength) {
                removeProjectile(i, GameEvent.ProjectileDespawned.WALL);
                continue;
            }
            float x1 = x0 + dirX * stepLength;
            float y1 = y0 + dirY * stepLength;
            if (Math.abs(x1) > map.halfSize || Math.abs(y1) > map.halfSize) {
                removeProjectile(i, GameEvent.ProjectileDespawned.OUT_OF_ARENA);
                continue;
            }
            projectiles.posX[i] = x1;
            projectiles.posY[i] = y1;
        }
    }

    /**
     * Шукає першого ворога, якого зачепить відрізок (політ кулі за тік або шматок променя).
     *
     * <p>Перевіряємо саме відрізок, а не лише кінцеву точку: за тік куля пролітає 0,6 м, а
     * найменший ворог має діаметр 0,5 м. Якщо дивитися тільки на точки, кулі час від часу
     * «перестрибували» б ворогів наскрізь (tunneling).
     *
     * @param projectile чий це політ: ворогів, яких цей снаряд уже зачепив, пропускаємо; −1 — промінь
     */
    private int firstEnemyOnSegment(float x0, float y0, float dirX, float dirY, float length, float radius,
                                    int projectile) {
        float midX = x0 + dirX * length * 0.5f;
        float midY = y0 + dirY * length * 0.5f;
        int n = enemyGrid.query(midX, midY, length * 0.5f + radius + EnemyArchetype.MAX_RADIUS, nearby);
        int best = -1;
        float bestT = Float.MAX_VALUE;
        for (int k = 0; k < n; k++) {
            int j = nearby[k];
            if (!enemies.alive[j]) {
                continue; // уже вбитий іншою кулею в цьому ж тіку
            }
            if (projectile >= 0 && projectiles.alreadyHit(projectile, j)) {
                continue;
            }
            float cx = enemies.posX[j] - x0;
            float cy = enemies.posY[j] - y0;
            // Проєкція центру ворога на напрям польоту, обмежена відрізком.
            float t = Math.max(0f, Math.min(length, cx * dirX + cy * dirY));
            float ex = cx - dirX * t;
            float ey = cy - dirY * t;
            float hitDistance = radius + enemies.type(j).radius;
            if (ex * ex + ey * ey <= hitDistance * hitDistance && t < bestT) {
                bestT = t;
                best = j;
            }
        }
        return best;
    }

    /**
     * Вороги ранять дотиком. Після удару гравець коротко невразливий: без цього десять ворогів
     * навколо знімали б 100 HP за пару тіків, і гравець не встигав би навіть зреагувати.
     *
     * <p>З lag compensation дотик має бути і зараз, і на екрані гравця. Себе гравець бачить
     * без затримки (prediction), а ворогів — трохи в минулому (інтерполяція). Без цієї перевірки
     * ворог, що женеться слідом, ранить ще до того, як на екрані торкнувся героя.
     */
    private void applyContactDamage() {
        if (rules.invulnerablePlayers()) {
            return;
        }
        for (PlayerEntity player : players) {
            if (player == null || !player.isAlive() || tick < player.invulnerableUntilTick) {
                continue;
            }
            int seen = rewindTick(viewTicks[player.clientIndex]);
            int damage = 0;
            int n = enemyGrid.query(player.posX, player.posY, PlayerEntity.RADIUS + EnemyArchetype.MAX_RADIUS, nearby);
            for (int k = 0; k < n; k++) {
                int j = nearby[k];
                if (!enemies.alive[j]) {
                    continue;
                }
                EnemyArchetype type = enemies.type(j);
                float dx = enemies.posX[j] - player.posX;
                float dy = enemies.posY[j] - player.posY;
                float touch = PlayerEntity.RADIUS + type.radius;
                if (dx * dx + dy * dy <= touch * touch && touchedOnScreen(player, j, touch, seen)) {
                    damage = Math.max(damage, type.contactDamage); // б'є найсильніший, а не всі разом
                }
            }
            if (damage == 0) {
                continue;
            }
            damage = Math.max(1, Math.round(damage * (1 - Math.min(0.6f, player.talent(Talents.Effect.ARMOR)))));
            float secondWind = player.talent(Talents.Effect.SECOND_WIND);
            if (damage >= player.hp && secondWind > 0 && player.secondWindReady) {
                // «Друге дихання»: замість падіння — трохи здоров'я і дві секунди спокою.
                player.secondWindReady = false;
                player.hp = Math.max(1, Math.round(player.maxHp() * secondWind));
                player.invulnerableUntilTick = tick + seconds(SECOND_WIND_INVULNERABILITY_SECONDS);
                events.add(new GameEvent.Hit(true, player.clientIndex, damage, false));
                continue;
            }
            int taken = Math.min(damage, player.hp);
            player.hp -= taken;
            player.damageReceived += taken;
            player.invulnerableUntilTick = tick + seconds(CONTACT_INVULNERABILITY_SECONDS);
            events.add(new GameEvent.Hit(true, player.clientIndex, damage, false));
            if (player.hp == 0) {
                player.state = PlayerState.STATE_DOWNED;
                player.velX = 0;
                player.velY = 0;
                player.reviveProgressTicks = 0;
                player.downedUntilTick = tick + seconds(DOWNED_SECONDS);
                events.add(new GameEvent.PlayerDowned(player.clientIndex));
            }
        }
    }

    /** Чи торкався ворог гравця в тому стані світу, який гравець бачив; −1 — перевіряти нема з чим. */
    private boolean touchedOnScreen(PlayerEntity player, int enemy, float touch, int seenTick) {
        if (seenTick < 0) {
            return true;
        }
        if (enemy >= history.count(seenTick) || history.generation(seenTick, enemy) != enemies.generation(enemy)) {
            return false; // на екрані цього ворога ще не було
        }
        float dx = history.posX(seenTick, enemy) - player.posX;
        float dy = history.posY(seenTick, enemy) - player.posY;
        return dx * dx + dy * dy <= touch * touch;
    }

    // ------------------------------------------------------------------------------------
    // Досвід і апгрейди
    // ------------------------------------------------------------------------------------

    /**
     * Кристали збирають лише живі гравці, і кожен кристал дістається одному — тому, хто
     * перший до нього дійшов. Досвід в кожного свій: у кооперативі це заохочує ділити арену,
     * а не стояти купкою.
     */
    private void collectPickups() {
        for (int i = 0; i < pickups.highWater(); i++) {
            if (!pickups.alive[i]) {
                continue;
            }
            if (tick >= pickups.expireTick[i]) {
                pickups.remove(i, tick);
                continue;
            }
            for (PlayerEntity player : players) {
                if (player == null || !player.isAlive()) {
                    continue;
                }
                float dx = pickups.posX[i] - player.posX;
                float dy = pickups.posY[i] - player.posY;
                float radius = player.pickupRadius();
                if (dx * dx + dy * dy <= radius * radius) {
                    gainExperience(player, pickups.value[i]);
                    pickups.remove(i, tick);
                    break;
                }
            }
        }
    }

    private void gainExperience(PlayerEntity player, int amount) {
        player.xp += amount;
        player.experienceGained += amount;
        while (player.xp >= PlayerEntity.experienceToNext(player.level)) {
            player.xp -= PlayerEntity.experienceToNext(player.level);
            player.level++;
            player.pendingLevelUps++;
        }
        if (player.pendingLevelUps > 0 && player.offerId == 0) {
            makeOffer(player);
        }
    }

    // ------------------------------------------------------------------------------------
    // Сундуки
    // ------------------------------------------------------------------------------------

    private void openChests() {
        int openTicks = seconds(Chests.OPEN_SECONDS);
        for (int left = chests.mask(); left != 0; left &= left - 1) {
            int spot = Integer.numberOfTrailingZeros(left);
            PlayerEntity opener = chests.update(spot, players, openTicks);
            if (opener != null) {
                loot(spot, opener);
            }
        }
    }

    /** Золото є завжди, а бонус — один з трьох і дістається всій живій команді. */
    private void loot(int spot, PlayerEntity opener) {
        int wave = Math.max(1, waves.wave());
        int gold = CHEST_GOLD_BASE + CHEST_GOLD_PER_WAVE * wave;
        chestGold += gold;
        ChestBonus bonus = ChestBonus.values()[random.nextInt(ChestBonus.values().length)];
        if (bonus == ChestBonus.HEAL && everyoneHealthy()) {
            bonus = ChestBonus.EXPERIENCE; // лікувати нікого — не марнуймо сундук
        }
        listener.onChestOpened(new ChestOpened(spot, opener.clientIndex, gold, bonus));
        if (bonus == ChestBonus.FURY) {
            furyUntilTick = tick + seconds(FURY_SECONDS);
            return;
        }
        for (PlayerEntity player : players) {
            if (player == null || !player.isAlive()) {
                continue;
            }
            if (bonus == ChestBonus.HEAL) {
                heal(player, CHEST_HEAL_FRACTION);
            } else {
                gainExperience(player, 8 + 4 * wave);
            }
        }
    }

    private boolean everyoneHealthy() {
        for (PlayerEntity player : players) {
            if (player != null && player.isAlive() && player.hp < player.maxHp()) {
                return false;
            }
        }
        return true;
    }

    /** Які сундуки зараз стоять: біт i — i-те місце на карті. */
    public int chestMask() {
        return chests.mask();
    }

    /**
     * Три різні апгрейди з тих, що ще не на максимумі. Якщо таких менше трьох, решту місць
     * займає лікування — гравцеві завжди є з чого обрати.
     */
    private void makeOffer(PlayerEntity player) {
        List<Upgrade> candidates = new ArrayList<>();
        for (Upgrade upgrade : Upgrade.values()) {
            if (upgrade != Upgrade.HEAL && player.canTake(upgrade)) {
                candidates.add(upgrade);
            }
        }
        for (int k = 0; k < player.offer.length; k++) {
            if (candidates.isEmpty()) {
                player.offer[k] = Upgrade.HEAL.id;
            } else {
                player.offer[k] = candidates.remove(random.nextInt(candidates.size())).id;
            }
        }
        player.offerId = nextOfferId;
        nextOfferId = nextOfferId == 0xFFFF ? 1 : nextOfferId + 1; // 0 означає «пропозиції немає»
        listener.onLevelUpOffer(player.clientIndex, player.offerId, player.offer.clone());
    }

    /**
     * Гравець обрав апгрейд. Усе перевіряється: чужий або застарілий {@code offerId}
     * (наприклад, повтор старого пакета) просто ігнорується.
     *
     * @return чи вибір прийнято
     */
    public boolean chooseUpgrade(int slot, int offerId, int choiceIndex) {
        PlayerEntity player = players[slot];
        if (player == null || player.offerId == 0 || player.offerId != offerId
                || choiceIndex < 0 || choiceIndex >= player.offer.length) {
            return false;
        }
        Upgrade upgrade = Upgrade.byId(player.offer[choiceIndex]);
        int newLevel;
        if (upgrade == Upgrade.HEAL) {
            if (player.isAlive()) {
                player.hp = Math.min(player.maxHp(), player.hp + HEAL_AMOUNT);
            }
            newLevel = 1;
        } else {
            newLevel = ++player.upgradeLevels[upgrade.ordinal()];
            if (upgrade == Upgrade.MAX_HP && player.isAlive()) {
                player.hp = Math.min(player.maxHp(), player.hp + MAX_HP_BONUS_HEAL);
            }
        }
        listener.onUpgradeApplied(slot, upgrade.id, newLevel);
        player.offerId = 0;
        player.pendingLevelUps--;
        if (player.pendingLevelUps > 0) {
            makeOffer(player);
        }
        return true;
    }

    // ------------------------------------------------------------------------------------
    // Спавн
    // ------------------------------------------------------------------------------------

    private void spawnEnemies() {
        int spawnedNow = 0;
        while (enemies.count() < waves.targetAlive() && spawnedNow < spawning.spawnPerTick()) {
            PlayerEntity anchor = randomPlayer(false);
            if (anchor == null) {
                return; // нікого немає — і спавнити нема для кого
            }
            // Спавнимо за межею екрана навколо випадкового гравця: вороги мають «приходити»,
            // а не з'являтися просто перед носом.
            if (!findSpawnPoint(anchor)) {
                return; // навколо самі стіни — спробуємо наступного тіку, гравець уже посунеться
            }
            float x = point[0];
            float y = point[1];
            EnemyArchetype type = waves.pickArchetype(random);
            for (int k = 0; k < WaveDirector.packSize(type); k++) {
                float jitterX = k == 0 ? 0 : (float) (random.nextDouble() - 0.5);
                float jitterY = k == 0 ? 0 : (float) (random.nextDouble() - 0.5);
                // move, а не просто сума: зграю біля стіни не можна розкидати по той бік.
                map.move(x, y, x + jitterX, y + jitterY, type.radius, point);
                if (enemies.spawn(type, point[0], point[1], tick, waves.hpMultiplier()) < 0) {
                    return; // сховище заповнене
                }
                totalSpawned++;
                spawnedNow++;
            }
        }
    }

    /** Вільне місце для будь-якого ворога; результат — у {@link #point}. З нього точно можна дійти: карта зв'язна. */
    private boolean findSpawnPoint(PlayerEntity anchor) {
        for (int attempt = 0; attempt < SPAWN_ATTEMPTS; attempt++) {
            double angle = random.nextDouble() * 2 * Math.PI;
            double distance = SPAWN_DISTANCE_MIN + random.nextDouble() * (SPAWN_DISTANCE_MAX - SPAWN_DISTANCE_MIN);
            float x = (float) (anchor.posX + Math.cos(angle) * distance);
            float y = (float) (anchor.posY + Math.sin(angle) * distance);
            if (!map.hasWalls() || map.fits(clampToArena(x), clampToArena(y), EnemyArchetype.MAX_RADIUS)) {
                point[0] = map.hasWalls() ? clampToArena(x) : x;
                point[1] = map.hasWalls() ? clampToArena(y) : y;
                return true;
            }
        }
        return false;
    }

    private PlayerEntity randomPlayer(boolean aliveOnly) {
        int candidates = 0;
        for (PlayerEntity player : players) {
            if (player != null && (!aliveOnly || player.isAlive())) {
                candidates++;
            }
        }
        if (candidates == 0) {
            return null;
        }
        int pick = random.nextInt(candidates);
        for (PlayerEntity player : players) {
            if (player != null && (!aliveOnly || player.isAlive()) && pick-- == 0) {
                return player;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------
    // Стан для реплікації і підсумки
    // ------------------------------------------------------------------------------------

    /** Складає поточний стан світу в списки для снапшота (у порядку зростання слотів). */
    public void collectState(List<PlayerState> outPlayers, List<EnemyState> outEnemies,
                             List<ProjectileState> outProjectiles, List<PickupState> outPickups) {
        for (PlayerEntity player : players) {
            if (player != null) {
                outPlayers.add(player.toSnapshot());
            }
        }
        for (int i = 0; i < enemies.highWater(); i++) {
            if (enemies.alive[i]) {
                outEnemies.add(new EnemyState(i, enemies.generation(i), enemies.archetype[i],
                        enemies.posX[i], enemies.posY[i], enemies.heading[i], enemies.hp[i] / enemies.maxHp[i]));
            }
        }
        for (int i = 0; i < projectiles.highWater(); i++) {
            if (projectiles.alive[i]) {
                outProjectiles.add(new ProjectileState(i, projectiles.generation(i), projectiles.archetype[i],
                        projectiles.posX[i], projectiles.posY[i], projectiles.heading[i]));
            }
        }
        for (int i = 0; i < pickups.highWater(); i++) {
            if (pickups.alive[i]) {
                outPickups.add(new PickupState(i, pickups.generation(i), pickups.value[i],
                        pickups.posX[i], pickups.posY[i]));
            }
        }
    }

    /** Підсумки матчу для {@code MATCH_END}: і ті, хто дограв, і ті, хто вийшов раніше. */
    public MatchEnd results(Outcome outcome, long durationMillis) {
        List<PlayerResult> results = new ArrayList<>();
        for (int slot = 0; slot < MAX_PLAYERS; slot++) {
            PlayerEntity player = players[slot] != null ? players[slot] : departed[slot];
            if (player == null) {
                continue;
            }
            FinalStatus status;
            if (players[slot] == null || outcome == Outcome.ABORTED) {
                status = FinalStatus.DISCONNECTED;
            } else if (outcome == Outcome.VICTORY && player.state != PlayerState.STATE_DEAD) {
                status = FinalStatus.SURVIVED;
            } else {
                status = FinalStatus.DIED;
            }
            results.add(new PlayerResult(slot, player.kills, player.damageDealt, player.damageReceived,
                    player.experienceGained, player.level, player.survivalTicks * 1000L / tickRate, status));
        }
        return new GameplayMessages.MatchEnd(outcome, waves.wave(), durationMillis, totalKilled, totalSpawned, chestGold,
                results);
    }

    /** Події, що сталися за останній тік. Список перезаписується наступним тіком. */
    public List<GameEvent> events() {
        return events;
    }

    public int tick() {
        return tick;
    }

    /** Скільки пострілів перевірено по минулому стану світу (метрика для експерименту lag compensation). */
    public long compensatedShots() {
        return compensatedShots;
    }

    public int runningTicks() {
        return runningTicks;
    }

    public int wave() {
        return waves.wave();
    }

    public EnemyStore enemies() {
        return enemies;
    }

    public ProjectileStore projectiles() {
        return projectiles;
    }

    public PickupStore pickups() {
        return pickups;
    }

    // ------------------------------------------------------------------------------------

    private int seconds(float seconds) {
        return Math.max(1, Math.round(seconds * tickRate));
    }

    private float clampToArena(float value) {
        return Math.max(-map.halfSize, Math.min(map.halfSize, value));
    }
}
