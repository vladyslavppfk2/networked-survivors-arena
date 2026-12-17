# Структура проєкту: що де лежить і за що відповідає

Короткий путівник по репозиторію. Архітектурні рішення і «чому так» — в [ARCHITECTURE.md](ARCHITECTURE.md) та [ADR.md](ADR.md); тут — «де шукати».

## 1. Верхній рівень

```
.
├── src/main/java/ua/diploma/survivors/
│   ├── protocol/       як байти виглядають на дроті: пакети, повідомлення, дельти, квитки
│   ├── game/           ігровий сервер
│   │   ├── net/        UDP, handshake, сесії гравців, /health
│   │   ├── match/      матч і його тік, метрики, звіт про результат
│   │   ├── replication/ що саме надіслати конкретному клієнту
│   │   └── sim/        сама гра: гравці, вороги, зброя, хвилі
│   ├── backend/        REST API на Spring Boot
│   │   ├── auth/       реєстрація, вхід, токени
│   │   ├── lobby/      лобі
│   │   ├── match/      квитки, прийом результатів, історія
│   │   ├── player/     профіль і статистика
│   │   ├── shop/       золото, покупки, спорядження героїв
│   │   ├── hero/       досвід кожного героя і дерево прокачки
│   │   └── common/     безпека, налаштування, помилки
│   └── bots/           боти для перевірок і пакетних експериментів
├── src/main/resources/ server-defaults.yaml (гра), application.yml і db/migration (backend), logback.xml
├── src/test/java/      тести — у тих самих пакетах, що й код
├── config/server.yaml  конфіг ігрового сервера для локального запуску
├── shared-protocol/    те, що мусить бути однаковим у Java і C#: версія протоколу, еталонні вектори
├── art/                спрайти для клієнта (0x72, CC0) — див. ART.md
├── experiments/        сценарії (scenarios/, генерує make_scenarios.py), сирі результати (results/, у git не йдуть),
│                       обробка analyze.py → report/ (таблиці й графіки для дипломної)
├── docs/               уся документація
├── build.gradle.kts    єдиний файл збірки: залежності і команди запуску
├── Dockerfile          один на два образи: game-server і backend
├── docker-compose.yml  PostgreSQL + backend + game server
├── .env.example        шаблон змінних для Docker Compose (копія → .env, у git не йде)
└── dev-keys/           ключі підпису квитків (генеруються, у git не йдуть)
```

Код в одному модулі, але **запускається окремими програмами** — `game.Main`, `backend.BackendApplication`, `bots.Main` і `bots.Experiment`. Гра і REST — різні процеси (ADR-002), щоб запити до API не впливали на рівність тіків.

**Хто від кого залежить:** `protocol` — ні від кого; `game` і `backend` — лише від `protocol`, одне про одного не знають; `game/sim` не знає про мережу. Це перевіряє `ArchitectureTest`.

Unity-клієнт — в окремому репозиторії [networked-survivors-client](https://github.com/vladyslavppfk2/networked-survivors-client).

## 2. `protocol` — протокол

Нічого не знає ні про гру, ні про сервер. Специфікація — [NETWORK_PROTOCOL.md](NETWORK_PROTOCOL.md).

| Пакет / клас | Відповідає за |
|---|---|
| `PacketType`, `ProtocolConstants`, `ProtocolException` | типи пакетів, ліміти (розмір payload, версія), помилка «зіпсований/чужий пакет» |
| `Hero`, `Gear`, `Loadout` | коди героїв і предметів та їх поєднання — спільні для backend і game server |
| `Talents` | дерево прокачки: вузли кожного героя, ціна, рівні з досвіду, перевірка маски |
| `packet/BitWriter`, `BitReader` | побітовий запис/читання (LSB-first) — основа всіх компактних форматів |
| `packet/IndexDelta` | кодування індексів сутностей приростами (5/10/18 біт) |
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

## 3. `game` — ігровий сервер

Внутрішня архітектура — [GAME_SERVER.md](GAME_SERVER.md).

| Пакет / клас | Відповідає за |
|---|---|
| `Main`, `GameServer` | точка входу; збирає все докупи, запускає і коректно зупиняє |
| `ServerConfig`, `ConfigLoader` | конфіг: `server-defaults.yaml` → файл `--config` → змінні `SURVIVORS_*`; перевірка діапазонів |
| `net/UdpTransport`, `PacketHandler`, `PacketSender` | потік вводу-виводу UDP, первинна перевірка пакетів, відправка |
| `net/PacketRouter`, `ConnectionTable` | до якого матчу/сесії належить пакет; handshake |
| `net/HandshakeCookies`, `RateLimiter` | захист від підробки адреси і флуду |
| `net/ClientSession` | усе про одного підключеного гравця: ack-и, надійний канал, буфер команд, події |
| `net/InputBuffer` | одна команда на тік, згладжування джитера, тік огляду для lag compensation |
| `net/EventQueue` | події для клієнта до підтвердження |
| `match/MatchRegistry`, `Match`, `MatchEvent` | матчі: власний потік і фіксований тік, фази, надійні повідомлення, розсилка снапшотів |
| `replication/ClientReplicator` | снапшот для конкретного клієнта: baseline, delta, зона інтересу, пріоритети, бюджет |
| `sim/World`, `WorldListener` | уся гра: рух, зброя, вороги, досвід, хвилі, смерть/підйом; без мережі |
| `sim/SlotAllocator`, `SpatialGrid` | слоти сутностей з поколіннями; просторова сітка для пошуку сусідів |
| `sim/PlayerEntity`, `PlayerMovement` | стан гравця і його рух (спільна з клієнтом формула) |
| `sim/EnemyArchetype`, `EnemyStore` | типи ворогів і їхнє SoA-сховище |
| `sim/Weapon`, `ProjectileStore`, `PositionHistory` | зброя, снаряди, історія позицій для lag compensation |
| `sim/PickupStore`, `sim/Upgrade`, `sim/WaveDirector` | кристали досвіду, апгрейди, хвилі |
| `match/MatchReporter`, `HttpMatchReporter` | звіт про результат у backend: черга на диску, повтори |
| `match/MatchMetrics`, `MetricsSink` | метрики матчу в CSV (`metrics/`) |
| `net/AdminHttpServer` | `/health` для Docker і моніторингу |
| `sim/GameMap`, `FlowField`, `Chests` | стіни і зіткнення з ними; обхід стін ворогами; сундуки. Самі карти — у `src/main/resources/maps/` |
| `sim/MovementVectors` | генерує еталонні траєкторії руху для перевірки C#-клієнта |

Ресурси: `src/main/resources/server-defaults.yaml` — усі параметри з коментарями. Приклад конфігу для запуску — `config/server.yaml`.

## 4. `backend` — REST API

Ендпоінти й правила — [BACKEND_API.md](BACKEND_API.md), схема БД — [DATABASE.md](DATABASE.md).

| Пакет / клас | Відповідає за |
|---|---|
| `auth/AuthService`, `RefreshTokenService` | реєстрація, вхід, JWT, одноразові refresh-токени |
| `lobby/LobbyService`, `Lobby` | лобі в пам'яті: склад, готовність, старт матчу |
| `match/MatchService`, `MatchReportValidator` | життєвий цикл матчу в базі, прийом і перевірка результату |
| `match/ConnectTokenIssuer` | підписує квитки на матч |
| `match/InternalMatchController` | ендпоінти `/internal/**` для game server-а |
| `shop/ShopService` | магазин: баланс, купівля, спорядження; `match/GoldReward` рахує золото за матч |
| `hero/HeroService` | досвід героїв після матчу, дерево прокачки (`GET /heroes`, `POST /heroes/{hero}/talents`) |
| `player/ProfileService`, `StatsService`, `LevelCurve` | профіль, досвід і рівень акаунта, статистика |
| `common/SecurityConfig`, `ServiceSecretFilter`, `AuthRateLimitFilter` | хто куди має доступ, обмеження частоти запитів |
| `common/BackendProperties`, `GlobalExceptionHandler` | налаштування; помилки у форматі RFC 9457 |

## 5. `bots` — боти

| Клас | Відповідає за |
|---|---|
| `Main` | `gradlew genKeys` (dev-ключі), `gradlew bots` (запуск N ботів зі звітом щосекунди) |
| `BotClient` | повноцінний клієнт без графіки: handshake, INPUT, розбір снапшотів (зокрема delta), надійні повідомлення, вибір апгрейдів |
| `DevTokens` | видача тестових connect token-ів замість backend |
| `BackendClient` | наскрізна перевірка: акаунти → лобі → квитки → результат у базі (`--backend URL`) |
| `Experiment` | `gradlew experiment`: для кожного сценарію й повтору — окремий game server, 4 боти, CSV у `experiments/results` |
| `InterpolationProbe` | що отримав бот і що показав би клієнт з різною затримкою інтерполяції — для похибки картинки |

## 6. Тести

Лежать у `src/test/java`, у тому самому пакеті, що й код. Найважливіші:

| Тест | Що гарантує |
|---|---|
| `protocol/replication/SnapshotCodecTest` | property-тест delta: клієнт відновлює рівно той світ, який сервер вважає надісланим (1200 випадкових світів × 4 формати) |
| `protocol/message/MessagesTest`, `BitPackingTest`, `TransportTest` | формати повідомлень, біт-пакування, ack/reliable |
| `game/sim/WorldTest` | правила гри, детермінізм, lag compensation, події снарядів |
| `game/replication/ClientReplicatorTest` | бюджет, синхронізація попри втрати, пріоритети, зона інтересу |
| `game/sim/GameMapTest` | читання і перевірка карти, зіткнення, промені |
| `game/sim/MovementVectorsTest` | еталонні вектори руху актуальні |
| `backend/LobbyAndMatchApiTest`, `AuthApiTest`, `ShopApiTest` | REST API зі справжнім PostgreSQL: від реєстрації до історії матчів, негативні кейси безпеки |
| `ArchitectureTest` | межі між частинами коду |
| `bots/BotServerIntegrationTest` | справжній сервер + боти через UDP з поганою мережею: з'єднання, повний матч, усі техніки реплікації разом |

## 7. Документація (`docs/`)

| Файл | Про що |
|---|---|
| [PROJECT_STATUS.md](PROJECT_STATUS.md) | що зроблено, що лишилось, відомі проблеми |
| [ARCHITECTURE.md](ARCHITECTURE.md), [ADR.md](ADR.md) | архітектура і рішення з обґрунтуванням |
| [NETWORK_PROTOCOL.md](NETWORK_PROTOCOL.md) | специфікація протоколу (байти на дроті) |
| [NETWORK_SYNCHRONIZATION.md](NETWORK_SYNCHRONIZATION.md) | prediction, інтерполяція, lag compensation |
| [GAME_SERVER.md](GAME_SERVER.md) | внутрішня будова сервера і стан реалізації |
| [BACKEND_API.md](BACKEND_API.md), [DATABASE.md](DATABASE.md) | REST API і схема БД |
| [UNITY_CLIENT.md](UNITY_CLIENT.md) | архітектура клієнта |
| [ART.md](ART.md) | графіка: який спрайт для чого, масштаб, ліцензія |
| [EXPERIMENTS.md](EXPERIMENTS.md), [PERFORMANCE.md](PERFORMANCE.md) | методика експериментів, перемикачі, метрики |
| [DEVELOPMENT_ROADMAP.md](DEVELOPMENT_ROADMAP.md) | фази розробки і критерії готовності |
