# Структура проєкту: що де лежить і за що відповідає

Короткий путівник по репозиторію. Архітектурні рішення і «чому так» — в [ARCHITECTURE.md](ARCHITECTURE.md) та [ADR.md](ADR.md); тут — «де шукати».

## 1. Верхній рівень

```
.
├── protocol-java/      спільна бібліотека протоколу (сервер і боти)
├── game-server/        авторитетний ігровий сервер (UDP, симуляція, реплікація)
├── load-testing/       боти: генератор ключів, видача тестових токенів, навантаження
├── backend/            Spring Boot: акаунти, лобі, квитки на матч, результати і статистика
├── shared-protocol/    те, що мусить бути однаковим у Java і C#: версія протоколу, еталонні вектори
├── experiments/        сценарії експериментів (scenarios/) і сирі результати (results/, у git не йдуть)
├── docs/               уся документація
├── buildSrc/           спільні налаштування Gradle для всіх Java-модулів (Java 25, тести, кодування)
├── gradle/, gradlew*   Gradle wrapper
├── docker-compose.yml  PostgreSQL + backend + game server
├── .env.example        шаблон змінних для Docker Compose (копія → .env, у git не йде)
└── dev-keys/           dev-ключі підпису connect token-ів (генеруються, у git не йдуть)
```

Unity-клієнт з'явиться в `unity-client/` (правила `.gitignore` для нього вже є).

## 2. `protocol-java` — протокол

Пакет `ua.diploma.survivors.protocol`. Нічого не знає ні про гру, ні про сервер — лише «як байти виглядають на дроті». Специфікація — [NETWORK_PROTOCOL.md](NETWORK_PROTOCOL.md).

| Пакет / клас | Відповідає за |
|---|---|
| `PacketType`, `ProtocolConstants`, `ProtocolException` | типи пакетів, ліміти (розмір payload, версія), помилка «зіпсований/чужий пакет» |
| `bits/BitWriter`, `BitReader` | побітовий запис/читання (LSB-first) — основа всіх компактних форматів |
| `bits/IndexDelta` | кодування індексів сутностей приростами (5/10/18 біт) |
| `packet/PacketHeader`, `PacketBuilder`, `PacketReader`, `PacketCrc` | 20-байтний заголовок, збирання і перевірка пакета з CRC32 |
| `packet/SequenceNumbers`, `DisconnectReason` | порівняння номерів по колу (u16), коди причин розриву |
| `transport/ReceivedPacketTracker`, `SentPacketLog` | ack/ackBits: що ми отримали, що з надісланого підтверджено/загублено |
| `transport/RttEstimator` | оцінка RTT і джитера |
| `transport/ReliableChannel` | надійні повідомлення поверх ненадійного UDP (повтори, порядок) |
| `transport/NetworkConditioner` | емуляція поганої мережі (затримка, джитер, втрати) для ботів і тестів |
| `token/ConnectToken(s)`, `Ed25519Keys` | connect token: підпис Ed25519 від backend, перевірка на сервері |
| `message/HandshakeMessages` | CONNECT_REQUEST / CHALLENGE / CONNECT_ACCEPT / DENY |
| `message/InputCommand`, `InputMessage` | команди гравця (рух, приціл, кнопки) з надлишковістю |
| `message/PingMessages` | PING / PONG |
| `message/ReliableMessage`, `ReliableMessageType` | формат і коди надійних повідомлень |
| `message/LifecycleMessages`, `GameplayMessages` | MATCH_STATE, PLAYER_JOINED/LEFT; хвилі, апгрейди, MATCH_END |
| `message/GameEvent` | події в снапшотах (влучання, смерті, лазер, снаряди) |
| `message/SnapshotMessage` | розібраний снапшот (те, що бачить клієнт) |
| `message/SnapshotFragments` | нарізка великого снапшота на фрагменти і збирання назад |
| `replication/Quantization` | квантизація: позиції, швидкості, кути, частка HP |
| `replication/SnapshotFormat` | як розбирати снапшоти (з прапорців CONNECT_ACCEPT) |
| `replication/EntityKind`, `EntityTable`, `WorldView` | схеми полів і «вид світу» в дротових значеннях |
| `replication/EntityDiff` | різниця baseline → новий світ (SPAWN/UPDATE/DESPAWN) |
| `replication/SnapshotCodec` | запис/читання снапшота в усіх режимах |
| `replication/ViewRing`, `SnapshotDecoder` | кільце baseline-ів; клієнтський декодер delta-снапшотів |

## 3. `game-server` — ігровий сервер

Пакет `ua.diploma.survivors.server`. Внутрішня архітектура — [GAME_SERVER.md](GAME_SERVER.md).

| Пакет / клас | Відповідає за |
|---|---|
| `Main`, `GameServer` | точка входу; збирає все докупи, запускає і коректно зупиняє |
| `config/ServerConfig`, `ConfigLoader` | конфіг: `server-defaults.yaml` → файл `--config` → змінні `SURVIVORS_*`; перевірка діапазонів |
| `network/UdpTransport`, `PacketHandler`, `PacketSender` | потік вводу-виводу UDP, первинна перевірка пакетів, відправка |
| `session/PacketRouter`, `ConnectionTable` | до якого матчу/сесії належить пакет; handshake |
| `session/HandshakeCookies`, `RateLimiter` | захист від підробки адреси і флуду |
| `session/ClientSession` | усе про одного підключеного гравця: ack-и, надійний канал, буфер команд, події |
| `session/InputBuffer` | одна команда на тік, згладжування джитера, тік огляду для lag compensation |
| `session/EventQueue` | події для клієнта до підтвердження |
| `match/MatchRegistry`, `Match`, `MatchEvent` | матчі: власний потік і фіксований тік, фази, надійні повідомлення, розсилка снапшотів |
| `replication/ClientReplicator` | снапшот для конкретного клієнта: baseline, delta, зона інтересу, пріоритети, бюджет |
| `sim/World`, `WorldListener` | уся гра: рух, зброя, вороги, досвід, хвилі, смерть/підйом; без мережі |
| `sim/SlotAllocator`, `SpatialGrid` | слоти сутностей з поколіннями; просторова сітка для пошуку сусідів |
| `sim/player/PlayerEntity`, `PlayerMovement` | стан гравця і його рух (спільна з клієнтом формула) |
| `sim/enemy/EnemyArchetype`, `EnemyStore` | типи ворогів і їхнє SoA-сховище |
| `sim/combat/Weapon`, `ProjectileStore`, `PositionHistory` | зброя, снаряди, історія позицій для lag compensation |
| `sim/pickup/PickupStore`, `sim/progression/Upgrade`, `sim/wave/WaveDirector` | кристали досвіду, апгрейди, хвилі |
| `metrics/MatchMetrics`, `MetricsSink` | метрики матчу в CSV (`metrics/`) |
| `admin/AdminHttpServer` | `/health` для Docker і моніторингу |
| `tools/MovementVectors` | генерує еталонні траєкторії руху для перевірки C#-клієнта |

Ресурси: `src/main/resources/server-defaults.yaml` — усі параметри з коментарями. Приклад конфігу для запуску — `game-server/config/server.yaml`.

## 4. `load-testing` — боти

| Клас | Відповідає за |
|---|---|
| `Main` | команди `gen-keys` (dev-ключі), `bots` (запуск N ботів зі звітом щосекунди) |
| `BotClient` | повноцінний клієнт без графіки: handshake, INPUT, розбір снапшотів (зокрема delta), надійні повідомлення, вибір апгрейдів |
| `DevTokens` | видача тестових connect token-ів замість backend |
| `BackendClient` | наскрізна перевірка: акаунти → лобі → квитки → результат у базі (`bots --backend URL`) |

## 5. Тести

Лежать поруч із кодом у `src/test/java` кожного модуля. Найважливіші:

| Тест | Що гарантує |
|---|---|
| `protocol-java/.../replication/SnapshotCodecTest` | property-тест delta: клієнт відновлює рівно той світ, який сервер вважає надісланим (1200 випадкових світів × 4 формати) |
| `protocol-java/.../message/MessagesTest`, `BitPackingTest`, `TransportTest` | формати повідомлень, біт-пакування, ack/reliable |
| `game-server/.../sim/WorldTest` | правила гри, детермінізм, lag compensation, події снарядів |
| `game-server/.../replication/ClientReplicatorTest` | бюджет, синхронізація попри втрати, пріоритети, зона інтересу |
| `game-server/.../tools/MovementVectorsTest` | еталонні вектори руху актуальні |
| `load-testing/.../BotServerIntegrationTest` | справжній сервер + боти через UDP з поганою мережею: з'єднання, повний матч, усі техніки реплікації разом |

## 6. Документація (`docs/`)

| Файл | Про що |
|---|---|
| [PROJECT_STATUS.md](PROJECT_STATUS.md) | що зроблено, що лишилось, відомі проблеми |
| [ARCHITECTURE.md](ARCHITECTURE.md), [ADR.md](ADR.md) | архітектура і рішення з обґрунтуванням |
| [NETWORK_PROTOCOL.md](NETWORK_PROTOCOL.md) | специфікація протоколу (байти на дроті) |
| [NETWORK_SYNCHRONIZATION.md](NETWORK_SYNCHRONIZATION.md) | prediction, інтерполяція, lag compensation |
| [GAME_SERVER.md](GAME_SERVER.md) | внутрішня будова сервера і стан реалізації |
| [BACKEND_API.md](BACKEND_API.md), [DATABASE.md](DATABASE.md) | REST API і схема БД |
| [UNITY_CLIENT.md](UNITY_CLIENT.md) | архітектура клієнта |
| [EXPERIMENTS.md](EXPERIMENTS.md), [PERFORMANCE.md](PERFORMANCE.md) | методика експериментів, перемикачі, метрики |
| [DEVELOPMENT_ROADMAP.md](DEVELOPMENT_ROADMAP.md) | фази розробки і критерії готовності |
