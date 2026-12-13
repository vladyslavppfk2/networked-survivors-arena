# Java Game Server — внутрішня архітектура

## 1. Пакети (модулі)

```
src/main/java/ua/diploma/survivors/game/
├── Main, GameServer             # запуск, shutdown hook, збирання частин докупи
├── ServerConfig, ConfigLoader   # record-и з перевірками, YAML + змінні середовища
├── net/                         # UdpTransport, PacketRouter, HandshakeCookies, RateLimiter,
│                                # ClientSession, InputBuffer, EventQueue, AdminHttpServer
├── match/                       # MatchRegistry, Match (потік і тік), MatchMetrics, MatchReporter → backend
├── replication/                 # ClientReplicator: baseline, дельта, зона інтересу, пріоритети, бюджет
└── sim/                         # World і все, що в ньому: PlayerEntity, EnemyStore, ProjectileStore,
                                 # Weapon, Upgrade, WaveDirector, SpatialGrid, PositionHistory,
                                 # GameMap, FlowField, Chests
```

Формати пакетів і снапшотів (`BitWriter/BitReader`, `PacketHeader`, `SnapshotCodec`, `Quantization`) — у сусідньому пакеті `protocol`: ними користуються і боти. `sim` не залежить від `net`, `match` і `replication` (перевіряє `ArchitectureTest`), тому гру можна крутити в тестах без мережі.

## 2. Потоки і взаємодія

```mermaid
flowchart LR
    NIC[(UDP socket)] --> IO["net-io thread<br/>receive + header check"]
    IO -->|"MPSC queue<br/>(PacketBuffer)"| ML1["match-A thread"]
    IO -->|MPSC queue| ML2["match-B thread"]
    IO -->|handshake| HS[Handshake<br/>stateless cookie]
    ML1 -->|send| NIC
    ML2 -->|send| NIC
    ML1 -->|"match result (record)"| P["persist executor<br/>(virtual threads)"]
    ML1 -->|"metrics records<br/>(SPSC ring)"| MW[metrics-writer]
    P -->|HTTP| BE[(Backend API)]
```

**Правила власності потоків:**

| Дані | Власник | Доступ з інших потоків |
|---|---|---|
| Стан матчу (сховища сутностей, гравці, `ClientView`) | потік матчу | заборонено |
| `ClientSession` (ack, RTT, reliable queue) | потік матчу | `net-io` тільки кладе пакети в чергу |
| Таблиця `addr → match` | `net-io` (читання), потік матчу (запис при connect/disconnect) | `ConcurrentHashMap` |
| Пул буферів | спільний, lock-free (`ArrayBlockingQueue` попередньо заповнена) | — |

`net-io` виконує тільки дешеві перевірки (розмір, magic, версія, CRC, rate limit) і маршрутизує буфер у чергу відповідного матчу. Handshake-пакети обробляються в `net-io` (stateless), після `CHALLENGE_RESPONSE` сесія передається в матч через ту ж чергу як команда `AddClient`.

Жодних `synchronized` усередині тіку; міжпотокова взаємодія — лише через черги.

## 3. Ігровий цикл матчу

Фіксований крок з накопичувачем часу і точним очікуванням (`LockSupport.parkNanos` + коротке активне очікування останні ~0,5 мс).

```
loop:
  now = nanoTime()
  while accumulator >= dt:
      tick++
      1. drainInbound()          # розбір пакетів, ack, reliable, INPUT → InputBuffer
      2. applyInputs()           # по одній команді на гравця
      3. playerMovement()
      4. weapons/fire()          # створення снарядів, hitscan через lagcomp
      5. enemyAi()               # seek + separation через SpatialGrid
      6. projectiles()           # рух + колізії через SpatialGrid
      7. combat()                # шкода, смерть, дроп XP
      8. pickups/xp()            # підбір, level-up → LEVEL_UP_OFFER
      9. waveDirector()          # спавн
     10. lagcomp.record(tick)    # запис позицій ворогів
     11. if tick % snapshotInterval == 0: replicate()   # для кожного клієнта
     12. reliable.flush(); heartbeats; timeouts
     13. metrics.endTick(durationNs, counters)
      accumulator -= dt
  park until next tick
```

Якщо тік займає довше за `dt`, цикл виконує кілька тіків поспіль (максимум 5, далі «пропуск» з метрикою `ticksDropped`), щоб не увійти в спіраль смерті.

## 4. Сховища сутностей (SoA)

```java
final class EnemyStore {
    final int capacity;
    final float[] posX, posY, velX, velY;
    final float[] hp;
    final byte[] archetype;
    final int[] generation;
    final boolean[] alive;
    final long[] despawnTick;     // для затримки повторного використання слота
    int count;
    // allocate()/free() через SlotAllocator (free-list з урахуванням despawnTick)
}
```

Ємність задається конфігом (напр. 4096 ворогів, 8192 снаряди) і виділяється один раз при старті матчу.

## 5. Просторове розбиття

`SpatialGrid` — рівномірна сітка (клітинка 4 м для колізій, 8 м для interest), перебудовується щотіку counting-sort-ом за індексом клітинки (O(n), без алокацій: масиви `cellStart[]`, `cellItems[]`). Використовується для:

- колізій снаряд → ворог;
- розштовхування ворогів (separation);
- пошуку ворогів біля гравця (контактна шкода);
- interest management (окремий екземпляр з більшою клітинкою).

## 6. AI ворогів

MVP: рух до найближчого живого гравця + separation від сусідів у сітці. Якщо при 1000+ ворогів це стане вузьким місцем — *flow field* на сітці (один BFS на гравця раз на N тіків) замість персонального пошуку. На карті зі стінами так і зроблено — див. рядки «Карта» й «Обхід стін» у §12.

## 7. Lag compensation

`PositionHistory`: кільце на `maxRewindTicks` (за замовчуванням 200 мс → 6 тіків на 30 Hz, 12 на 60 Hz) з копіями `posX/posY/alive/generation` ворогів. `HitscanResolver` для пострілу з `viewTick`:

1. `t = clamp(viewTick, tick − maxRewindTicks, tick)`;
2. промінь перевіряється проти позицій ворогів на тік `t` (з інтерполяцією між тіками, якщо клієнт інтерполює з дробовим тіком);
3. шкода застосовується до **поточного** стану ворога (якщо він ще живий і того ж покоління).

Деталі та обмеження — у [NETWORK_SYNCHRONIZATION.md](NETWORK_SYNCHRONIZATION.md) §6.

**Як реалізовано (Phase 6):** `sim/PositionHistory` — кільце на `maxRewindTicks + 2` тіків, записується в кінці кожного тіку (рівно той стан, що йде в снапшот). Межа відкату — 200 мс (константа `World.MAX_REWIND_SECONDS`). Тік огляду береться цілий, без інтерполяції між тіками. Промінь у минулому перевіряється простим перебором ворогів: лазер стріляє раз на 0,6 с, і навіть 1000 ворогів — це мікросекунди. Кількість компенсованих пострілів — `World.compensatedShots()`.

## 8. Персистентність результатів

Коли заходить перший гравець, матч повідомляє backend (`POST /internal/matches/{id}/started`), а в момент завершення передає незмінний `MatchEnd` у `MatchReporter`. Потік матчу на мережу й диск не чекає: усе робить віртуальний потік у `HttpMatchReporter`.

1. Звіт записується у `pending-results/<matchId>.json`.
2. `POST /internal/matches/{id}/result` — до 5 спроб з паузами 1, 2, 4, 8 с.
3. Backend прийняв (2xx) — файл видаляється. Відмовив остаточно (400, 404, 409, 422) — звіт пишеться в лог і теж видаляється: повтор не допоможе.
4. Backend недоступний (або 401/5xx) — файл лишається; папка обходиться при старті сервера і далі щохвилини.

Повтори безпечні: backend розпізнає вже прийнятий звіт. Якщо всі вийшли, сервер вимикають або матч упав, надсилається звіт з результатом `ABORTED`. Матчі з dev-токенами backend не знає і відповідає 404 — це нормально. Без `backend.secret` звітування вимкнено.

## 9. Метрики

Збираються в потоці матчу в примітивні лічильники, раз на секунду (і на кожен тік — опційно для експериментів) записуються в SPSC-кільце → `metrics-writer` → CSV/JSON. Див. перелік у [PERFORMANCE.md](PERFORMANCE.md) §4.

## 10. Життєвий цикл матчу

```mermaid
stateDiagram-v2
    [*] --> WaitingForPlayers: перший валідний connect token
    WaitingForPlayers --> Countdown: усі з roster надіслали CLIENT_READY / таймаут 30 с (≥1 гравець)
    Countdown --> Running: 3 с
    Running --> Ended: усі гравці мертві / досягнуто цілі / усі відключились
    Ended --> Closing: MATCH_END підтверджено або 5 с
    Closing --> [*]: звільнення ресурсів, звіт у backend
```

Правила: гравець, що відключився, може перепідключитися з тим самим токеном (якщо не прострочений) або новим з backend; смерть → стан `downed` на 15 с (союзник може підняти), далі `dead` до кінця хвилі.

## 11. Graceful shutdown

Shutdown hook: перевести всі матчі в `Ended(reason=server_shutdown)`, надіслати `DISCONNECT(8)` тричі, дочекатися звітів у backend до 5 с, закрити канал.

## 12. Стан реалізації (Phase 4–5)

Симуляція винесена з `Match` у `sim/World`: світ не знає про мережу, на вхід отримує команди на тік, на вихід дає стан і події. `Match` лише перекладає пакети в команди і стан у снапшоти.

| Що | Де | Правила |
|---|---|---|
| Вороги (SoA) | `sim/EnemyStore`, `SlotAllocator` | слот звільняється з затримкою 2 с і новим поколінням (6 біт) |
| Типи ворогів | `EnemyArchetype` | `GRUNT` 2,6 м/с, 30 HP, r 0,45, дотик 10, 1 XP; `RUNNER` 4,2 м/с, 14 HP, r 0,35, дотик 6, 1 XP; `BRUTE` 1,8 м/с, 140 HP, r 0,7, дотик 20, 5 XP; `SWARMER` 5 м/с, 6 HP, r 0,25, дотик 4, 1 XP, з'являються зграйкою по 5 |
| AI | `World.moveEnemies` | до найближчого живого гравця + розштовхування з сусідами; швидкість обмежена 1,5 × базової |
| Просторова сітка | `sim/SpatialGrid` | клітинка 1 м, counting sort щотіку, перебудова до і після руху ворогів |
| Зброя | `sim/Weapon` | `BOLT` (лучниця): поки затиснуто FIRE — снаряд у напрямку `aim`, 0,3 с, 18 м/с, 10 шкоди, 21,6 м, крит 10 % ×2. `LASER` (маг): FIRE, hitscan 12 м у першого ворога, 0,5 с, 22 шкоди, крит 15 %, подія `HITSCAN`. `NOVA`: сама, кожні 2 с кільце з 8 (+2 за рівень) снарядів, 8 шкоди. `AURA`: сама, кожні 0,5 с 4 шкоди всім у радіусі 2 м (+0,3 за рівень). Шкода +25 % за рівень зброї, × `might` |
| Герої | `sim/HeroStats` | основна зброя, HP і швидкість: лицар `SWORD` 180 HP 5,8 м/с; лучниця `BOLT` 100 HP 6 м/с; маг `LASER` 80 HP 6 м/с; гном `AXE` 120 HP 5,6 м/с. Апгрейди чужої основної зброї не пропонуються. Обґрунтування — [GAME_DESIGN.md](GAME_DESIGN.md) |
| Меч і сокира | `World.swing`, `ProjectileStore.hit` | `SWORD`: дуга 130°, 2,8 м, 12 шкоди всім у ній, 0,5 с, відкидає на 1,6 м (великих менше), працює з lag compensation. `AXE`: 18 шкоди, 9 м, 0,8 с, пробиває 3 ворогів (+1 за рівень), кожного б'є раз |
| Влучання | `World.firstEnemyOnSegment` | перевіряється відрізок польоту за тік (без «тунелювання»), перший по ходу ворог |
| Контактна шкода | `World.applyContactDamage` | б'є найсильніший ворог з тих, що торкаються; 0,5 с невразливості після удару |
| Падіння і смерть | `World.updateDownedPlayers` | HP 0 → `DOWNED` на 15 с; живий товариш у радіусі 1,5 м протягом 3 с піднімає (прогрес повільно спадає, якщо відійти) — 30 % HP і 2 с невразливості; не підняли → `DEAD` (подія `PLAYER_DIED`) до початку наступної хвилі, тоді — поруч із живим, 50 % HP |
| Хвилі і спавн | `sim/WaveDirector`, конфіг `spawning.*` | хвиля кожні `waveSeconds` (60 с); тримає `min(maxEnemies, 12 + 10 × (хвиля − 1))` ворогів на відстані 16–20 м від випадкового гравця, HP ворогів × (1 + 0,2 × (хвиля − 1)); ваги типів: GRUNT 6, RUNNER 3 (з 2-ї хвилі), SWARMER 2 (з 3-ї), BRUTE 1 (з 4-ї). Режим `frozen` для експериментів — стала кількість `frozenEnemies`, без хвиль |
| Досвід | `sim/PickupStore`, `World.collectPickups` | вбитий ворог лишає кристал (XP типу, живе 60 с); підбирає перший живий гравець у радіусі `pickupRadius` (1 м + 0,75 за рівень MAGNET); XP у кожного свій; до наступного рівня — 5 × рівень |
| Апгрейди | `sim/Upgrade`, `World.chooseUpgrade` | на кожен рівень — пропозиція з 3 різних апгрейдів, ще не на максимумі (решта — HEAL); поки гравець не обрав, наступна не відкривається. MAX_HP +20 HP/рівень, MOVE_SPEED +8 %, MIGHT +10 % шкоди, HASTE −8 % перезарядки, MAGNET +0,75 м |
| Фази матчу | `Match.advancePhase`, конфіг `match.*` | WAITING → COUNTDOWN, коли всі з ростера надіслали `CLIENT_READY` (або через `readyTimeoutSeconds` від першого входу); 3 с відліку → RUNNING; ENDED: усі лежать/мертві — DEFEAT, минуло `durationSeconds` (600) — VICTORY; після `MATCH_END` ще `endLingerSeconds` і `DISCONNECT(MATCH_ENDED)`. Усі вийшли — ABORTED, матч закривається за таймаутом |
| Вихід і повернення | `World.removePlayer/addPlayer` | персонаж того, хто вийшов, зберігається: при поверненні гравець отримує його назад; у `MATCH_END` такий гравець — `DISCONNECTED` |
| Події | `net/EventQueue` | у кожному снапшоті всі непідтверджені (до 64); підтвердження — `lastSnapshotTick` з INPUT |
| Карта | `sim/GameMap`, `resources/maps/*.txt`, конфіг `simulation.map` | сітка клітинок по 1 м; `none` — порожня арена (так за замовчуванням, щоб заміри були порівнянні). Сервер не стартує, якщо на карті є прохід, вужчий за 2 клітинки, недосяжне місце або стіна біля старту |
| Зіткнення зі стінами | `GameMap.move` | рух кроками до 0,25 м, коло виштовхується зі стіни по нормалі; якщо місця немає — лишається, де стояло. Одна функція для гравців і ворогів |
| Обхід стін | `sim/FlowField` | відстані до найближчого гравця, перерахунок кожні 0,2 с; ворог іде до сусідньої точки з меншою відстанню |
| Стіни й зброя | `World` | стіна зупиняє снаряди, промінь і меч, аура проходить крізь неї |
| Сундуки | `sim/Chests` | одночасно 7, не ближче 12 м до гравців; відкривається, якщо живий гравець 2 с стоїть у радіусі 1,5 м; відкриті замінюються на новій хвилі. Золото 20 + 5 × хвиля і бонус команді: лікування 40 %, досвід 8 + 4 × хвиля або ×1,5 шкоди на 15 с |
| Паритет руху | `sim/MovementVectors` | `shared-protocol/movement-vectors/player-movement.json` і `player-movement-walls.json`; тест звіряє файли з поточним кодом |

Випадковість світу — лише `SplittableRandom` з seed матчу: однакові seed і команди дають однаковий матч (перевіряється тестом).

## 13. Реплікація (Phase 6)

Кожна техніка вмикається окремим прапорцем `replication.*`, щоб експерименти могли порівнювати їх по одній.

| Прапорець | Де | Що робить |
|---|---|---|
| `quantization` | `protocol/replication/Quantization`, `SnapshotFormat` | позиції 16 біт (1/64 м), швидкості 11, напрямки 6–8, HP 5 біт; власний гравець — завжди float32 |
| `mode: delta` | `ClientReplicator`, `EntityDiff`, `ViewRing` | снапшот від останнього підтвердженого (кільце 32 надісланих видів); незмінне не передається |
| `budgetBytes` | `ClientReplicator.selectWithinBudget` | у delta-режимі снапшот не більший за бюджет; що не влізло — у наступному |
| `priority: accumulator` | там само | накопичувач на сутність: `+1000` для появи/зникнення, інакше `вага × 1/(1 + d/10 м)`; вага: снаряд 2, ворог 1, кристал 0,5; відправлені скидаються в 0 |
| `interest: grid` | `ClientReplicator.filterByInterest` | лише сутності ближче 22 м від гравця; виходять — далі 26 м (гістерезис) |
| `projectiles: events` | `World.spawnProjectile`, `Match` | снаряди не в стані, а подіями появи/зникнення; без прапорця події снарядів відфільтровуються |
| `lagCompensation` | `World.fireLaser`, `PositionHistory` | лазер перевіряється по позиціях на тік огляду стрільця |

**Квантизація на сервері (рішення до §5.4 протоколу):** симуляція тримає точні float; квантується лише мережевий вид світу (`WorldView`). Похибка не накопичується, бо delta рахується між квантованими значеннями, а не між float. Виняток — старт і напрямок снарядів: їх сервер прив'язує до сітки протоколу одразу при пострілі (в усіх режимах), щоб події снарядів відтворювали траєкторію точно.

**Обмеження:** події (`HIT`, `ENEMY_KILLED` тощо) поки не фільтруються зоною інтересу — вони малі, але при дуже великій арені це варто додати. Радіуси зони інтересу — константи (`ClientReplicator.INTEREST_RADIUS` / `INTEREST_EXIT_RADIUS`).

**Вимір (Docker, 400 ворогів у режимі frozen, 3 боти, 40 мс, 3 % втрат, 25 с):** `full` — ≈2,06 МБ на бота, 323 снапшоти (кожен ріжеться на ~7 фрагментів, і втрата будь-якого губить весь снапшот); усі техніки разом — ≈0,29 МБ на бота, 368 снапшотів (кожен в одному пакеті). Трафік — приблизно у 7 разів менший.
