# Архітектура системи

## 1. Мета і принципи

Система складається з трьох незалежно розгортуваних процесів (Unity-клієнт, Java game server, Java backend API) і бази PostgreSQL.

Ключові принципи:

1. **Сервер — єдине джерело істини.** Клієнт надсилає лише *наміри* (input commands, вибір апгрейду). Позиції ворогів, влучання, шкода, смерть, досвід розраховує тільки game server.
2. **Реальний час відокремлений від персистентності.** Ігровий цикл ніколи не звертається до БД і не виконує блокуючий I/O. Результат матчу передається в backend асинхронно після завершення.
3. **Мережевий шар не знає про конкретну гру.** `snapshot`, `delta`, `quantization`, `interest`, `reliability` працюють з абстрактними *реплікованими сутностями* та *схемами полів*, а не з класами `Enemy` чи `Weapon`. Це дозволяє показати мережеву підсистему як окрему інженерну розробку.
4. **Кожна оптимізація вмикається конфігурацією.** Без перекомпіляції можна перемикати full/delta, quantization, interest management, prediction тощо — це основа контрольованих експериментів.
5. **Вимірювання з першого дня.** Метрики (час тіку, байти на клієнта, RTT, помилка позиції) збираються з Phase 3, а не додаються в кінці.

## 2. Компонентна схема

```mermaid
flowchart LR
    subgraph Client["Unity Client (C#)"]
        UI[UI / HUD]
        GP[Gameplay View]
        SYNC[Synchronization<br/>prediction · reconciliation · interpolation]
        NET[Net Transport<br/>UDP socket thread]
        REST[REST client]
        UI --> REST
        GP --> SYNC --> NET
    end

    subgraph GS["Java Game Server"]
        IO[UDP I/O thread]
        SESS[Session / Reliability]
        MATCH[Match loop<br/>fixed timestep]
        SIM[Simulation<br/>players · enemies · projectiles · combat]
        REPL[Replication<br/>snapshot · delta · quant · interest]
        MET[Metrics]
        IO <--> SESS <--> MATCH
        MATCH --> SIM
        MATCH --> REPL
        MATCH --> MET
    end

    subgraph BE["Java Backend API (Spring Boot)"]
        AUTH[Auth / JWT]
        LOBBY[Lobby]
        HIST[Match history / Stats]
    end

    DB[(PostgreSQL)]

    NET <-- "UDP, custom binary protocol" --> IO
    REST <-- "HTTPS / JSON" --> AUTH
    REST <--> LOBBY
    REST <--> HIST
    MATCH -- "match result (HTTP, async, після матчу)" --> HIST
    BE --> DB
```

## 3. Розподіл відповідальності

| Процес | Відповідає за | Ніколи не робить |
|---|---|---|
| Unity Client | Ввід, рендер, локальне передбачення руху свого гравця, інтерполяція інших сутностей, UI, діагностичний оверлей | Не вирішує влучання, шкоду, смерть, спавн ворогів |
| Game Server | Сесії UDP, авторитетна симуляція, валідація вводу, бойова система, реплікація стану, lag compensation, метрики | Не звертається до PostgreSQL, не зберігає паролі |
| Backend API | Реєстрація/логін, профілі, лобі, видача *match ticket*, приймання та валідація результатів, статистика | Не бере участі в ігровому тіку |
| PostgreSQL | Користувачі, профілі, матчі, учасники, результати, розблокування | Не зберігає позиції сутностей і снапшоти |

## 4. Наскрізний сценарій (від логіну до результатів)

```mermaid
sequenceDiagram
    autonumber
    participant C as Unity Client
    participant B as Backend API
    participant G as Game Server
    participant DB as PostgreSQL

    C->>B: POST /auth/login
    B->>DB: перевірка password_hash
    B-->>C: access JWT + refresh token
    C->>B: POST /lobbies (створити) / POST /lobbies/{id}/join
    C->>B: GET /lobbies/{id} (polling 1 с)
    C->>B: POST /lobbies/{id}/start (host)
    B->>DB: INSERT matches (status=ALLOCATED)
    B-->>C: match ticket (адреса сервера, підписаний connect token)
    C->>G: UDP CONNECT_REQUEST(connect token)
    G->>G: перевірка підпису Ed25519, строку дії, roster
    G-->>C: CHALLENGE(cookie)
    C->>G: CHALLENGE_RESPONSE(cookie)
    G-->>C: CONNECT_ACCEPT(clientIndex, tickRate, ...)
    loop Матч (30 Hz sim, 20 Hz snapshots)
        C->>G: INPUT (останні N команд)
        G-->>C: SNAPSHOT (delta/quantized/interest-filtered)
    end
    G-->>C: MATCH_END (reliable)
    G->>B: POST /internal/matches/{id}/result (service token, async)
    B->>B: валідація (roster, тривалість, межі значень)
    B->>DB: UPDATE matches, INSERT match_participants, UPDATE profiles
    C->>B: GET /matches/{id}
```

Game server **не потребує** запиту до backend під час підключення: connect token підписаний приватним ключем backend і перевіряється публічним ключем (див. ADR-006). Це прибирає синхронну залежність реального часу від REST/БД.

## 5. Потоки виконання (огляд)

| Процес | Потік | Роль |
|---|---|---|
| Game Server | `net-io` (1) | Читає UDP-датаграми, базова валідація (розмір, magic, CRC), кладе в inbound-чергу матчу |
| Game Server | `match-<id>` (1 на матч) | Фіксований цикл: drain inbound → simulate → replicate → send |
| Game Server | `persist` (virtual threads) | Відправка результатів матчу в backend, retry |
| Game Server | `metrics-writer` (1) | Скидає метрики у CSV/JSON, не блокує цикл |
| Unity Client | main thread | Gameplay, prediction, interpolation, рендер |
| Unity Client | `udp-recv` (1) | Блокуючий `Socket.ReceiveFrom` → `ConcurrentQueue<byte[]>` (пул буферів) |

Детально — у [GAME_SERVER.md](GAME_SERVER.md) та [UNITY_CLIENT.md](UNITY_CLIENT.md).

## 6. Структура репозиторію

```
NetworkedSurvivors/
├── README.md
├── docker-compose.yml               # postgres + backend + game-server
├── .env.example                     # без реальних секретів
├── settings.gradle.kts              # Gradle multi-project для всіх Java-модулів
├── build.gradle.kts
├── gradle/libs.versions.toml        # єдиний каталог версій
│
├── protocol-java/                   # Java-реалізація протоколу (lib)
│   └── src/main/java/.../protocol/  # BitWriter/BitReader, PacketHeader, messages, codecs
├── game-server/                     # окремий процес (без Spring)
│   └── src/main/java/.../server/    # network, session, match, sim, replication, lagcomp, metrics
├── backend/                         # Spring Boot застосунок
│   └── src/main/resources/db/migration/   # Flyway V1__init.sql, ...
├── load-testing/                    # headless-боти + сценарії експериментів (використовує protocol-java)
├── shared-protocol/
│   ├── PROTOCOL_VERSION             # одне число, перевіряється обома сторонами
│   ├── test-vectors/*.json          # байт-у-байт еталонні пакети для C# і Java тестів
│   └── movement-vectors/*.json      # еталонні траєкторії руху (паритет prediction)
├── unity-client/                    # Unity-проєкт (створюється через Unity Hub)
│   └── Assets/Scripts/...           # див. UNITY_CLIENT.md
├── analysis/                        # Python-скрипти обробки результатів експериментів
├── experiments/
│   ├── scenarios/*.yaml             # конфігурації експериментів
│   └── results/                     # CSV/JSON (у .gitignore, крім підсумкових)
└── docs/
```

Чому `protocol-java` окремо від `game-server`: той самий код кодеків використовують сервер і Java-боти навантажувального тестування — немає дублювання і боти гарантовано говорять тим самим протоколом.

Чому C#-реалізація протоколу не генерується автоматично: протокол бітово-упакований і невеликий (~20 типів повідомлень). Ручна реалізація + спільні **test vectors** (JSON з hex-байтами та очікуваними полями) дешевша і прозоріша за кодогенератор. Обидві сторони проганяють ті самі вектори в unit-тестах.

## 7. Конфігурація

- **Game server:** один YAML-файл (`server.yaml`) + перевизначення через змінні середовища. Секція `replication` містить усі перемикачі експериментів (`mode: full|delta`, `quantization: on|off`, `interest: off|grid`, `priority: off|accumulator`, `projectiles: state|events`, `lagCompensation: on|off`, `tickRate`, `snapshotRate`, `budgetBytesPerSnapshot`).
- **Backend:** `application.yml` + профілі Spring (`dev`, `docker`, `test`), секрети тільки зі змінних середовища.
- **Client:** `ScriptableObject` `NetConfig` + параметри командного рядка (для запуску кількох інстансів і скриптових сценаріїв).
- **Мережеві умови:** вбудований `NetworkConditioner` (затримка, джитер, втрати, перестановка; seed для відтворюваності) у транспорті сервера та клієнта — ADR-009.

## 8. Архітектурні ризики та вузькі місця

| # | Ризик | Наслідок | Як знижуємо |
|---|---|---|---|
| R1 | Розбіжність симуляції руху між C# (клієнт) і Java (сервер) | Постійні корекції / «смикання» при reconciliation | Простий кінематичний рух без фізичного рушія Unity; однакові формули; `movement-vectors` у тестах обох сторін; допуск похибки + плавна корекція |
| R2 | Сотні ворогів не вміщуються в один UDP-пакет (MTU) | Фрагментація IP, втрати цілих снапшотів | Бюджет байтів на снапшот + priority accumulator; app-level фрагментація тільки для базового режиму `full` |
| R3 | Вороги рухаються постійно → наївна delta («змінилось/ні») майже нічого не дає | Слабкий результат delta compression | Delta-кодування *значень* (малі зсуви відносно baseline у меншій кількості біт) + interest management; це сформульовано як гіпотеза дослідження |
| R4 | O(n²) колізії ворог–снаряд і ворог–ворог | Час тіку > бюджету при 1000+ сутностей | Uniform grid / spatial hash, SoA-масиви, відсутність алокацій у циклі |
| R5 | GC-паузи JVM | Нерівномірний тік, стрибки p95/p99 | Пули об'єктів, примітивні масиви, ZGC/G1 з тюнінгом, вимірювання p95/p99 тіку |
| R6 | Немає `tc netem` на Windows | Неможливо емулювати мережу на машині розробки | Вбудований seeded conditioner (основний), `netem` у Docker-контейнері сервера як перехресна перевірка |
| R7 | Unity-клієнт важко автоматизувати для масових експериментів | Мало повторюваних вимірювань | Java-боти для навантаження і трафіку; Unity з відтворенням записаного вводу для експериментів напряму A |
| R8 | Обсяг роботи (гра + 3 сервіси + дослідження) | Не встигнути до захисту | Вертикальні зрізи: спочатку 2 гравці + 10 ворогів end-to-end; контент гри мінімальний; backend — у Phase 7 |
| R9 | Підробка пакетів / spoofing / amplification через UDP | Атаки, некоректний стан | Підписаний connect token, challenge-cookie, CRC, ліміти розміру, відповідь не більша за запит до завершення handshake |
| R10 | Клієнтський годинник і сервер розходяться | Невірна затримка інтерполяції, некоректний rewind | Оцінка серверного тіку за RTT/pong, згладжування; сервер обмежує rewind (≤ 200 мс) |

## 9. Що свідомо **не** входить у проєкт

- Матчмейкінг між кількома фізичними game server-ами (один сервер, кілька матчів у ньому; реєстр серверів — розширення).
- Host migration, peer-to-peer.
- Античіт понад серверну авторитетність і валідацію вводу.
- Мобільні платформи, консолі.
