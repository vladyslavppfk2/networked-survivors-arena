# Дорожня карта розробки

Принцип: **вертикальні зрізи**. Кожна фаза закінчується працюючою системою end-to-end і пройденими тестами, а не набором напівготових модулів. Оцінки — у робочих тижнях при ~15–20 год/тиждень; уточнюються після Phase 3.

```mermaid
gantt
    dateFormat  X
    axisFormat  %s
    title Фази (тижні)
    section Основа
    P1 Архітектура           :done, p1, 0, 1
    P2 Інфраструктура         :p2, 1, 2
    P3 Базова мережа          :p3, 2, 4
    section Гра
    P4 Мультиплеєр-геймплей   :p4, 4, 7
    P5 Survivors-геймплей     :p5, 7, 9
    section Дослідження
    P6 Мережеві оптимізації   :p6, 9, 12
    P7 Backend і БД           :p7, 12, 14
    P8 Тестування й експерименти :p8, 14, 17
    P9 Поліровка              :p9, 17, 19
```

Backend свідомо пізно: до Phase 7 game server приймає **dev-токени** (підписані локальним тестовим ключем утилітою з `load-testing`), тож мережу і гру можна розвивати без REST/БД.

## Phase 2 — Інфраструктура (≈1 тиждень)

- Gradle multi-project: `protocol-java`, `game-server`, `backend`, `load-testing`; version catalog; JUnit 5.
- Каркас Spring Boot backend з `/actuator/health` і Flyway `V1__init.sql`.
- `docker-compose.yml`: postgres (healthcheck), backend, game-server; `.env.example`.
- Unity-проєкт (створюється вручну в Unity Hub), asmdef-структура, EditMode-тест «hello».
- (Рішення) окремий `dotnet test`-проєкт для чистого C#-коду протоколу — щоб CI/CLI міг тестувати C# без Unity.
- `git init`, `.gitignore`, GitHub Actions: `gradle build` + `dotnet test`.

**Критерій:** `docker compose up` піднімає всі сервіси зі здоровими health checks; `gradlew build` зелений.

## Phase 3 — Базова мережа (≈2 тижні)

- `protocol-java` і C#: `BitWriter/BitReader`, заголовок, CRC, PING/PONG, handshake, DISCONNECT, INPUT, найпростіший SNAPSHOT (позиції гравців, float32, full).
- Test vectors + тести на обох сторонах.
- AckTracker, RttEstimator, ReliableChannel (з unit-тестами на втрату/перестановку).
- NetworkConditioner на обох сторонах.
- Метрики сервера (тік, байти) + CSV-вивід з першого дня.
- Java-бот, що підключається і рухається.

**Критерій:** 2 Unity-клієнти + бот у одному матчі бачать один одного; при 5 % втрат і 100 мс з'єднання тримається, reliable-повідомлення доходять (інтеграційний тест бот↔сервер).

## Phase 4 — Мультиплеєр-геймплей (≈3 тижні)

- `PlayerMovement` у Java і C# + `movement-vectors` паритет-тести.
- Prediction, reconciliation, ErrorSmoother, ServerClock, jitter-буфер вводу.
- Інтерполяція інших гравців.
- Вороги (10–50, seek + separation, SoA + SpatialGrid), снаряди (режим `state` спершу), колізії, шкода, смерть.
- Режими синхронізації A перемикаються конфігом; оверлей F3.

**Критерій:** двоє гравців разом вбивають ворогів; при 100 мс RTT власний рух без відчутної затримки; корекції < 1/с при 0 % втрат.

## Phase 5 — Survivors-геймплей (≈2 тижні)

- WaveDirector, 3–4 архетипи ворогів, XP-кристали, рівні, `LEVEL_UP_OFFER`/`UPGRADE_CHOICE`.
- 3–4 зброї (включно з однією hitscan), апгрейди характеристик.
- Downed/revive, кінець матчу, `MATCH_END`, екран результатів (поки без БД).

**Критерій:** повний матч 10 хв на 2–4 гравці від старту до екрану результатів.

## Phase 6 — Мережеві оптимізації (≈3 тижні)

- `FieldSchema` + Quantizer; ClientView/ViewRing + delta; фрагментація для `full`.
- InterestManager з гістерезисом; PriorityAccumulator + бюджет.
- Снаряди-події; lag compensation (PositionHistory, HitscanResolver).
- Кожна функція — окремий прапор і окремі unit-тести (delta round-trip на випадкових світах: `decode(encode(world, baseline), baseline) == quantize(world)`).

**Критерій:** 1000 ворогів, 4 боти, усі комбінації прапорів працюють без розсинхронізації (property-тест + 10-хвилинний soak-тест).

## Phase 7 — Backend і персистентність (≈2 тижні)

- Auth (register/login/refresh/logout), профілі, лобі, match ticket з Ed25519 connect token.
- Internal result endpoint з валідацією; MatchResultReporter у game server.
- Історія матчів і статистика в Unity UI.

**Критерій:** реальний потік логін → лобі → матч → результат у БД → історія в клієнті; інтеграційні тести з Testcontainers.

## Phase 8 — Тестування і експерименти (≈3 тижні)

- `runExperiment`, сценарії напрямів A та Б, пакетний запуск.
- Логи ground truth, офлайн-скрипти помилок позиції, графіки.
- Перехресна перевірка з `tc netem` у Docker.
- Прогони, аналіз, таблиці для дипломної.

**Критерій:** усі графіки розділу «Експериментальна частина» генеруються однією командою з сирих даних.

## Phase 9 — Поліровка (≈2 тижні)

- UI/UX, ефекти влучань, звук; GPU instancing для ворогів; SSE для лобі (опційно).
- Документація відповідає реалізації; інструкція розгортання.
- Відео-демо для захисту.

---

## Стратегія тестування

| Рівень | Що | Інструменти | Коли |
|---|---|---|---|
| Unit (Java) | BitWriter/Reader, квантизація, CRC, ack/RTT, reliable, delta round-trip, interest, priority, колізії, рух, бій | JUnit 5, AssertJ, jqwik (property-based, опційно) | з Phase 3 |
| Unit (C#) | Ті ж кодеки, квантизація, рух, інтерполяція, reconciliation | NUnit (Unity Test Framework / `dotnet test`) | з Phase 3 |
| Крос-мовні | Test vectors протоколу; movement-vectors руху | спільні JSON | з Phase 3 / 4 |
| Інтеграційні мережеві | Бот ↔ реальний сервер у процесі тесту: handshake, втрати, перестановки, дублікати, таймаут, перепідключення | JUnit + NetworkConditioner | з Phase 3 |
| Інтеграційні backend | REST + БД + безпека | Spring Boot Test, Testcontainers | Phase 7 |
| Навантажувальні | N ботів × M ворогів, soak 10–30 хв, витоки пам'яті | `load-testing` | з Phase 6 |
| Ручні (Unity) | Відчуття керування, візуальні артефакти | чек-лист у кожній фазі | постійно |

Регресійний мінімум у CI: усі unit- та крос-мовні тести + інтеграційний мережевий тест «2 боти, 100 ворогів, 3 % втрат, 30 с — без розсинхронізації і з доставкою всіх reliable-повідомлень».
