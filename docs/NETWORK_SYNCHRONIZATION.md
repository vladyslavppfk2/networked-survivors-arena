# Синхронізація: prediction, reconciliation, interpolation, lag compensation

Позначення: `tickDt` — крок симуляції (33,3 мс при 30 Hz), `RTT` — час туди й назад, `interpDelay` — затримка інтерполяції.

## 1. Синхронізація годинника

Клієнт підтримує оцінку **поточного серверного тіку** `serverClock.Tick` (дробову):

- початкове значення з `CONNECT_ACCEPT.serverTick + RTT/2`;
- кожен снапшот дає вимір `snapshot.serverTick + RTT/2/tickDt`; оцінка підтягується до нього плавно (зміна швидкості ходу годинника на ±5 %), а не стрибком; стрибок лише при розбіжності > 10 тіків.

Клієнт **випереджає** сервер: команди мають прибувати *до* тіку, на якому їх буде виконано. Цільове випередження = `RTT/2 + 1–2 тіки` (запас на джитер). Сервер повідомляє в снапшоті, скільки команд лежить у його jitter-буфері для цього клієнта — клієнт коригує темп (±5 %), щоб тримати 1–2.

## 2. Рух і reconciliation

```mermaid
sequenceDiagram
    autonumber
    participant In as Input
    participant P as Client Predictor
    participant H as InputHistory
    participant S as Server

    In->>P: cmd #41 (W)
    P->>P: pos = Move(pos, cmd#41)  (одразу на екрані)
    P->>H: зберегти (#41, predictedPos)
    P->>S: INPUT [#38..#41]
    In->>P: cmd #42
    P->>P: pos = Move(pos, cmd#42)
    P->>S: INPUT [#39..#42]
    S->>S: тік T: виконати #41 → authPos
    S-->>P: SNAPSHOT(tick T, lastProcessedInput=#41, ownPos=authPos)
    P->>H: відкинути ≤ #41
    alt |authPos − predicted(#41)| < ε (0,01 м)
        P->>P: нічого не робимо
    else розбіжність
        P->>P: pos = authPos
        P->>P: replay #42.. (Move для кожної непідтвердженої)
        P->>P: visualOffset += (oldPos − newPos), згасає за ~100 мс
    end
```

Ключові деталі:

- `Move()` — чиста функція `(state, cmd, dt, arena) → state`, ідентична в C# і Java; колізії гравця лише з межами арени та статичними перешкодами (не з ворогами — інакше передбачення потребувало б передбачати ворогів). Контакт з ворогами дає шкоду, але не блокує рух — це свідоме **ігрове рішення заради передбачуваності**.
- Візуальне згладжування (`ErrorSmoother`) зміщує лише *відображення*, логічна позиція одразу коректна.
- Метрики: кількість корекцій/с, середня та максимальна величина корекції.

## 3. Інтерполяція інших сутностей

```mermaid
sequenceDiagram
    participant S as Server
    participant B as SnapshotBuffer
    participant R as Renderer

    S-->>B: snapshot tick 100
    S-->>B: snapshot tick 103
    S-->>B: snapshot tick 106
    Note over R: renderTick = serverClock.Tick − interpDelay
    R->>B: стан на renderTick = 104.5?
    B-->>R: lerp(snap103, snap106, 0.5)
```

- `interpDelay` за замовчуванням = `2 × snapshotInterval` (≈100 мс при 20 Hz) — переживає втрату одного снапшота.
- Якщо наступного снапшота немає (втрати), дозволена **екстраполяція** до 100 мс за останньою швидкістю (для гравців) або утримання позиції (для ворогів) — конфігуровано; потім об'єкт «замерзає».
- Через бюджет/пріоритети сутність може оновлюватись не в кожному снапшоті: інтерполятор зберігає для кожної сутності **власні** дві останні точки `(tick, pos)`, а не покладається на сусідні снапшоти.
- Метрика: *position error* = відстань між відображеною позицією сутності та ground truth сервера на тому ж тіку (рахується офлайн з логів).

## 4. Реплікація снапшотів і delta

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant S as Server

    S-->>C: SNAPSHOT tick 300 (baseline 0, повний)
    C->>S: INPUT(lastSnapshotTick=300)
    S-->>C: SNAPSHOT tick 303 (baseline 300)
    S--xC: SNAPSHOT tick 306 (baseline 300) — втрачено
    C->>S: INPUT(lastSnapshotTick=303)
    S-->>C: SNAPSHOT tick 309 (baseline 303)
    Note over C: має view(303) → застосовує delta
    Note over S,C: Якщо baseline відсутній у клієнта —<br/>снапшот відкидається, lastSnapshotTick не росте,<br/>сервер переходить на повний снапшот після 32 тіків
```

## 5. Бій: снаряди (події) та hitscan (lag compensation)

```mermaid
sequenceDiagram
    autonumber
    participant C as Client (стрілець)
    participant S as Server
    participant O as Client (інший гравець)

    C->>S: INPUT cmd#90 (fire=1, aim=α, viewTick=v)
    Note over C: локально показує лише спалах зброї<br/>(снаряд не створюється до підтвердження — опція «predicted projectile» досліджується окремо)
    S->>S: тік T: перевірка cooldown, створення снаряда id=512, spawnTick=T
    S-->>C: SNAPSHOT events: PROJECTILE_SPAWN(512, origin, α, T)
    S-->>O: SNAPSHOT events: PROJECTILE_SPAWN(512, origin, α, T)
    C->>C: симулює снаряд від T (з урахуванням поточного serverClock)
    O->>O: симулює снаряд від T
    S->>S: тік T+7: колізія снаряда з ворогом → шкода
    S-->>C: events: PROJECTILE_DESPAWN(512, hit), HIT(enemy, 25)
    S-->>O: events: PROJECTILE_DESPAWN(512, hit), HIT(enemy, 25)
```

**Hitscan з lag compensation:**

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant S as Server
    participant H as PositionHistory

    Note over C: бачить ворога E на renderTick v = 1000
    C->>S: INPUT(fire hitscan, aim, viewTick = 1000)
    S->>S: поточний тік 1006
    S->>S: t = clamp(1000, 1006 − maxRewind, 1006)
    S->>H: позиції ворогів на тік t
    H-->>S: E був на лінії вогню
    S->>S: шкода E (поточний стан, якщо E живий і того ж покоління)
    S-->>C: events: HIT(E, dmg)
```

## 6. Lag compensation — межі застосування

| Аспект | Рішення |
|---|---|
| Що перемотуємо | Позиції **ворогів** (цілі в PvE). Гравців не перемотуємо — кооператив, PvP немає |
| Для якої зброї | Лише hitscan (лазер/рейлган). Фізичні снаряди симулюються сервером від моменту отримання команди |
| Максимальний rewind | 200 мс (конфіг); `viewTick` поза вікном обрізається — клієнт не може «замовити» довільне минуле |
| Ціна | Пам'ять `ворогів × тіків × 9 Б`, CPU — перевірка променя в сітці історичного тіку |
| Побічний ефект | Ворог, що «вже відбіг», отримує шкоду — у кооперативі це прийнятно (немає жертви-людини, яка відчула б несправедливість) |
| Що вимірюємо | Частка пострілів, що влучили б «як бачив гравець» (за логами клієнта), з/без компенсації при RTT 0/50/100/200 мс |

## 7. Параметри (значення за замовчуванням)

| Параметр | Значення | Де |
|---|---|---|
| `tickRate` | 30 Hz | сервер |
| `snapshotInterval` | 2 тіки (15 Hz) — для 60 Hz сим ставиться 3 (20 Hz) | сервер |
| Надлишковість вводу | 4 команди | клієнт |
| `interpDelay` | 2 × snapshot interval | клієнт |
| Макс. екстраполяція | 100 мс | клієнт |
| Поріг reconciliation ε | 0,01 м | клієнт |
| Час згасання візуальної помилки | 100 мс | клієнт |
| `maxRewind` | 200 мс | сервер |
| Ціль jitter-буфера вводу | 1–2 команди | сервер |

Усі значення конфігуровані і будуть уточнені вимірюваннями.
