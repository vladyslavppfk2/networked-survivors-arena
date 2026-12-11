# Мережевий протокол (UDP) — специфікація v1

Цей документ — **єдине джерело правди** для C# (Unity) та Java (`protocol-java`) реалізацій. Будь-яка зміна формату збільшує `PROTOCOL_VERSION` і супроводжується оновленням test vectors у `shared-protocol/test-vectors/`.

## 1. Загальні правила

| Правило | Значення |
|---|---|
| Транспорт | UDP, один порт сервера (за замовчуванням `7777`) |
| Максимальний розмір датаграми | **1200 байт** (з заголовком) — нижче типового MTU з запасом на IPv6/VPN, без IP-фрагментації |
| Порядок байтів | little-endian для всіх байт-вирівняних полів |
| Біт-пакування | у payload снапшотів і вводу; біти пишуться LSB-first у 32-бітні слова, слова — little-endian (схема Gaffer `BitPacker`) |
| Порівняння sequence (u16) | з урахуванням переповнення: `a > b ⇔ (a > b && a − b ≤ 32768) || (a < b && b − a > 32768)` |
| Тіки | `u32`, монотонні в межах матчу (60 Hz → вистачить на ~2,2 роки) |
| Цілісність | CRC32 (IEEE) по всьому пакету з `crc = 0`, з «сіллю» `protocolId ‖ version` на початку обчислення — пакети іншої версії відкидаються як пошкоджені |

## 2. Заголовок пакета (20 байт)

| Offset | Розмір | Поле | Опис |
|---|---|---|---|
| 0 | 2 | `protocolId` | `0x5341` («SA») |
| 2 | 1 | `version` | версія протоколу, наразі `1` |
| 3 | 1 | `type` | тип пакета (§3) |
| 4 | 4 | `crc32` | контрольна сума (див. §1) |
| 8 | 4 | `sessionKey` | випадковий ключ сесії з `CONNECT_ACCEPT`; `0` до встановлення з'єднання |
| 12 | 2 | `sequence` | номер цього пакета у напрямку відправника |
| 14 | 2 | `ack` | найбільший отриманий `sequence` від іншої сторони |
| 16 | 4 | `ackBits` | біт *i* = отримано пакет `ack − 1 − i` (32 попередні) |
| 20 | … | payload | залежить від `type` |

Будь-який пакет після handshake (включно з INPUT і SNAPSHOT) несе `ack/ackBits`, тому **підтвердження безкоштовні** і не вимагають окремих ACK-пакетів. На їх основі рахуються RTT, втрати та підтвердження надійних повідомлень і baseline снапшотів.

## 3. Типи пакетів

| Код | Тип | Напрям | Надійність | Призначення |
|---|---|---|---|---|
| `0x01` | `CONNECT_REQUEST` | C→S | повтор кожні 250 мс, до 10 с | Connect token від backend; padding до 1000 Б (анти-amplification) |
| `0x02` | `CHALLENGE` | S→C | — | Stateless cookie |
| `0x03` | `CHALLENGE_RESPONSE` | C→S | повтор кожні 250 мс | Cookie + connect token |
| `0x04` | `CONNECT_ACCEPT` | S→C | повтор на кожен дубль `CHALLENGE_RESPONSE` | Параметри сесії |
| `0x05` | `CONNECT_DENY` | S→C | — | Причина відмови |
| `0x06` | `DISCONNECT` | обидва | надсилається 3 рази | Причина |
| `0x10` | `PING` | обидва | ненадійний | Heartbeat + вимірювання часу |
| `0x11` | `PONG` | обидва | ненадійний | Відповідь на PING |
| `0x20` | `INPUT` | C→S | ненадійний, надлишковий | Команди вводу |
| `0x30` | `SNAPSHOT` | S→C | ненадійний | Стан світу (один пакет) |
| `0x31` | `SNAPSHOT_FRAGMENT` | S→C | ненадійний | Фрагмент великого снапшота (лише режим `full`) |
| `0x40` | `RELIABLE` | обидва | надійний, впорядкований | Контейнер надійних повідомлень (§7) |

### 3.1 Handshake і життєвий цикл з'єднання

```mermaid
stateDiagram-v2
    [*] --> Disconnected
    Disconnected --> SendingRequest: є match ticket
    SendingRequest --> SendingResponse: CHALLENGE
    SendingRequest --> Failed: DENY / timeout 10 с
    SendingResponse --> Connected: CONNECT_ACCEPT
    SendingResponse --> Failed: DENY / timeout 10 с
    Connected --> Connected: INPUT ↔ SNAPSHOT, PING/PONG
    Connected --> Disconnected: DISCONNECT / немає пакетів 5 с
    Failed --> [*]
```

Сервер **не створює стан** до `CHALLENGE_RESPONSE`: cookie = `HMAC-SHA256(serverSecret, clientAddr ‖ clientPort ‖ timestamp)[0..16] ‖ timestamp`, дійсний 10 с. Це захищає від spoofing-а адреси і від вичерпання пам'яті підробленими запитами. Відповідь сервера до завершення handshake завжди менша за запит.

### 3.2 Payload-и handshake

**`CONNECT_REQUEST`**: `tokenLen u16`, `token[tokenLen]` (≤ 512), нульовий padding до 1000 Б.

**Connect token** (формується backend, для клієнта непрозорий):

| Поле | Тип |
|---|---|
| `tokenVersion` | u8 |
| `matchId` | UUID (16 Б) |
| `userId` | UUID (16 Б) |
| `displayName` | u8 len + UTF-8 (≤ 32 Б) |
| `rosterCount` | u8, далі `rosterCount × UUID` |
| `issuedAt`, `expiresAt` | i64 epoch ms |
| `nonce` | 16 Б |
| `signature` | Ed25519, 64 Б, над усіма попередніми байтами |

**`CHALLENGE`**: `cookie[24]`.
**`CHALLENGE_RESPONSE`**: `cookie[24]`, `tokenLen u16`, `token`.
**`CONNECT_ACCEPT`**:

| Поле | Тип | Опис |
|---|---|---|
| `sessionKey` | u32 | випадковий, далі в кожному заголовку |
| `clientIndex` | u8 | 0..3 |
| `playerEntityId` | u16 | id власної сутності гравця |
| `tickRate` | u8 | Hz |
| `snapshotInterval` | u8 | снапшот кожні N тіків |
| `serverTick` | u32 | для початкової синхронізації годинника |
| `replicationFlags` | u16 | біти: quantization, delta, interest, projectileEvents, lagComp, priority — клієнт обирає декодер |
| `arenaHalfSize` | f32 | межі для деквантування |

**`CONNECT_DENY`** / **`DISCONNECT`**: `reason u8` (`1` invalid token, `2` expired, `3` match full, `4` not in roster, `5` version mismatch, `6` timeout, `7` kicked, `8` server shutdown, `9` match ended).

### 3.3 `PING` / `PONG`

`PING`: `pingId u16`, `senderTimeUs u64`.
`PONG`: `pingId u16`, `echoTimeUs u64`, `serverTick u32`, `serverProcessingUs u32`.

Надсилається кожні 500 мс кожною стороною (heartbeat). З'єднання вважається розірваним після **5 с** без жодного валідного пакета. RTT також оцінюється з `ack` (час відправки кожного `sequence` зберігається в кільцевому буфері на 1024 записи); згладжування EWMA α = 0,1, джитер — EWMA абсолютного відхилення.

## 4. `INPUT` (клієнт → сервер)

Надсилається кожен клієнтський тік. Містить **останні до 4 непідтверджених команд** — втрата окремого пакета не призводить до втрати вводу.

| Поле | Біти | Опис |
|---|---|---|
| `lastSnapshotTick` | 32 | тік останнього *отриманого* снапшота (baseline для delta) |
| `newestViewTick` | 32 | тік інтерполяції, який клієнт відображав, коли створив найновішу команду |
| `firstCommandSeq` | 32 | seq першої команди в пакеті |
| `commandCount` | 3 | 1..4 |
| для кожної команди: | | |
| `moveX`, `moveY` | 8 + 8 | знакові, −127..127 → вектор руху (сервер нормалізує, якщо довжина > 1) |
| `aimAngle` | 12 | 0..4095 → 0..2π |
| `buttons` | 4 | біт0 fire, біт1 ability, біт2 dash, біт3 interact |
| `viewTickOffset` | 6 | `newestViewTick − viewTick` цієї команди |

Сервер виконує **рівно одну команду на тік** для кожного гравця з невеликого jitter-буфера (за замовчуванням ціль — 1–2 команди в буфері). Якщо команди немає — повторюється остання (з `fire = 0`). Команди з seq ≤ вже оброблених відкидаються.

## 5. `SNAPSHOT` (сервер → клієнт)

### 5.1 Заголовок снапшота (біт-пакований)

| Поле | Біти | Опис |
|---|---|---|
| `serverTick` | 32 | |
| `baselineTick` | 32 | `0` = повний снапшот, інакше тік, відносно якого закодовано delta |
| `lastProcessedInput` | 32 | seq останньої обробленої команди цього клієнта (для reconciliation) |
| `eventFrom` | 16 | перший `eventSeq` у секції подій |
| секції | — | own player → інші гравці → вороги → снаряди (режим `state`) → pickups → події |

### 5.2 Ідентифікація сутностей

`entityId` на дроті = **індекс слота (u16)**. Разом зі спавном передається `generation` (6 біт). Клієнт зберігає `generation` для кожного слота; оновлення застосовується лише до сутності поточного покоління. Сервер не перевикористовує слот раніше ніж через 2 с після despawn (≥ максимальний вік baseline) — це прибирає «застарілі оновлення для нової сутності».

### 5.3 Записи сутностей

Сутності в секції відсортовані за індексом; індекс кодується як **приріст від попереднього** (varint: 4/8/16 біт за префіксом), що дає ~5–9 біт на запис замість 16.

Операція запису (2 біти):

| Код | Операція | Вміст |
|---|---|---|
| `00` | `UPDATE` | маска змінених полів + значення (абсолютні або delta відносно baseline) |
| `01` | `SPAWN` | `generation`, `archetype`, усі поля |
| `10` | `DESPAWN` | причина (2 біти: died / out of interest / expired / other) |
| `11` | `FULL` | усі поля без маски (використовується в режимі `full`) |

Сутності, що є в baseline і не змінились (або не помістились у бюджет — §5.6), у снапшот **не потрапляють**: клієнт переносить їхній стан з baseline.

### 5.4 Схеми полів і квантизація

Схеми описані декларативно (`FieldSchema`) і однакові для обох сторін. Якщо `quantization = off`, усі дробові поля передаються як `float32`, цілі — без змін.

**Гравець** (завжди реплікується всім, ніколи не відфільтровується interest management):

| Поле | Квантовано | Без квантизації | Примітка |
|---|---|---|---|
| `pos.x`, `pos.y` | 16 + 16 біт, діапазон ±512 м, крок 1/64 м | 32 + 32 | для **власного** гравця завжди float32 — точність reconciliation |
| `vel.x`, `vel.y` | 11 + 11 біт, ±32 м/с, крок 1/32 | 32 + 32 | |
| `aim` | 12 біт | 32 | |
| `hp` | 10 біт (0..1023) | 16 | |
| `state` | 3 біти | 3 | alive / downed / dead / dashing … |
| `level`, `xp` | лише власний гравець | | |

**Ворог:**

| Поле | Квантовано | Без квантизації |
|---|---|---|
| `pos.x`, `pos.y` | 16 + 16 біт **або** delta: 1 біт `small` + 2 × 7 біт (±1 м відносно baseline) | 32 + 32 |
| `heading` | 6 біт (5,6°) | 32 |
| `hpFraction` | 5 біт | 16 |
| `archetype` | 4 біти (лише у SPAWN) | 4 |

**Снаряд (режим `state`):** `pos` як у ворога, `heading` 8 біт, `archetype` 4 біти.
**Pickup (XP-кристал):** `pos` 16+16 (лише в SPAWN; нерухомий), `value` 4 біти.

> Сервер **сам** квантує позиції ворогів після кожного тіку, якщо квантизація увімкнена (або тримає точне значення окремо від мережевого — залежить від сутності; рішення фіксується в Phase 6). Мета — щоб клієнт і сервер бачили однакові значення і похибка не накопичувалась.

### 5.5 Baseline і delta compression

Використовується схема Quake 3 / Gaffer:

1. Для кожного клієнта сервер зберігає кільце з 32 останніх **надісланих видів світу** (`ClientView`): для кожної сутності — квантований стан, який клієнт матиме після отримання снапшота.
2. Клієнт у кожному `INPUT` повідомляє `lastSnapshotTick`.
3. Сервер кодує новий снапшот відносно `ClientView(lastSnapshotTick)` — цей стан клієнт гарантовано має.
4. Якщо baseline старіший за 32 снапшоти або невідомий → повний снапшот (`baselineTick = 0`).
5. Клієнт тримає таке саме кільце отриманих видів; якщо `baselineTick` відсутній у нього — снапшот відкидається (і сервер незабаром відправить повний, бо `lastSnapshotTick` не просувається).

### 5.6 Бюджет і пріоритети (ADR-007)

Режими `delta`/`priority`: снапшот для клієнта збирається до `budgetBytes` (за замовчуванням 1180 Б payload, конфігуровано до 4 пакетів). Кожна сутність має накопичувач пріоритету:

```
priority += baseWeight(archetype) × distanceFactor(d) × dt
```

Сутності сортуються за пріоритетом; ті, що вмістились, відправляються, і їхній накопичувач обнуляється. Події, SPAWN/DESPAWN і гравці мають найвищий пріоритет. Далекі вороги автоматично оновлюються рідше — це і є *adaptive update rate*.

### 5.7 Фрагментація (лише базовий режим `full`)

`SNAPSHOT_FRAGMENT`: `serverTick u32`, `fragmentIndex u8`, `fragmentCount u8` (≤ 64), `data`. Клієнт збирає фрагменти одного тіку; якщо прийшов фрагмент новішого тіку, незібраний старий відкидається. Втрата одного фрагмента = втрата всього снапшота — це навмисно показує вартість наївного підходу в експериментах.

### 5.8 Interest management

Якщо увімкнено: клієнт отримує сутності в радіусі `interestRadius` (за замовчуванням 22 м — видима область камери + запас) від свого гравця, з **гістерезисом** (`exitRadius = interestRadius + 4 м`), щоб сутності на межі не блимали. Вихід із зони кодується `DESPAWN(reason = out of interest)`. Гравці та події з прапором `global` (смерть гравця, бос) надсилаються завжди.

## 6. Секція подій у снапшоті

Події — одноразові факти, що мають гарантовано дійти, але не потребують окремого надійного каналу: кожна має `eventSeq u16` (на клієнта). Сервер включає в кожен снапшот **усі події, ще не підтверджені** (підтвердження = клієнт повідомив `lastSnapshotTick` ≥ тіку снапшота, де подію вперше надіслали). Клієнт ігнорує дублікати за `eventSeq`.

| Подія | Поля |
|---|---|
| `PROJECTILE_SPAWN` | `projectileId u16`, `archetype 4b`, `origin` (квантовано), `direction 12b`, `spawnTick u32`, `ownerIndex 2b` |
| `PROJECTILE_DESPAWN` | `projectileId u16`, `reason 2b` (hit / expired / blocked) |
| `HIT` (косметична) | `targetId u16`, `damage 12b`, `crit 1b` |
| `PLAYER_DOWNED` / `PLAYER_REVIVED` | `clientIndex 2b` (global) |

У режимі `projectiles = events` снаряди **не** входять у секцію сутностей; клієнт симулює їхній рух від `spawnTick` за тим самим законом, що й сервер.

## 7. Надійні повідомлення (`RELIABLE`)

Для рідкісних критичних подій життєвого циклу.

```
RELIABLE payload:
  messageCount u8
  repeat:
    messageId   u16   (послідовний на з'єднання)
    messageType u8
    length      u16
    data[length]
```

- Відправник тримає кожне повідомлення в черзі, доки пакет, що його ніс, не буде підтверджено через `ack/ackBits`. Повтор — якщо не підтверджено за `max(1,25 × RTT, 100 мс)`.
- Отримувач доставляє повідомлення **строго по порядку** `messageId`; приходи поза порядком буферизуються (вікно 256).
- Кілька повідомлень пакуються в один пакет до ліміту розміру.

| Код | Повідомлення | Напрям | Вміст |
|---|---|---|---|
| `0x01` | `MATCH_STATE` | S→C | `phase` (lobby/countdown/running/ended), `phaseStartTick` |
| `0x02` | `PLAYER_JOINED` / `0x03` `PLAYER_LEFT` | S→C | `clientIndex`, `displayName` |
| `0x04` | `WAVE_STARTED` | S→C | `waveNumber`, `startTick` |
| `0x05` | `LEVEL_UP_OFFER` | S→C | `offerId`, 3 × `upgradeId u16` |
| `0x06` | `UPGRADE_APPLIED` | S→C | `clientIndex`, `upgradeId`, `newLevel` |
| `0x07` | `MATCH_END` | S→C | результат, тривалість, статистика по гравцях |
| `0x81` | `UPGRADE_CHOICE` | C→S | `offerId`, `choiceIndex` |
| `0x82` | `CLIENT_READY` | C→S | — (сцену завантажено) |

## 8. Валідація на сервері

Пакет відкидається **без відповіді**, якщо:

1. розмір < 20 або > 1200 байт;
2. `protocolId`/`version`/CRC не збігаються;
3. невідомий `type` або тип не дозволений у поточному стані з'єднання;
4. `sessionKey` не відповідає адресі відправника;
5. `sequence` вже отримано або він старший за вікно 1024;
6. довжина payload не відповідає очікуваній для типу; біт-рідер вийшов за межі буфера;
7. перевищено ліміт частоти (за замовчуванням 120 пакетів/с з адреси; лічильник з token bucket).

Семантична валідація вводу: вектор руху нормалізується; `viewTick` обмежується `[serverTick − maxRewindTicks, serverTick]`; `fire` обмежується швидкострільністю зброї на сервері; вибір апгрейду приймається лише для активного `offerId`. Кількість відкинутих пакетів за причинами йде в метрики.

## 9. Test vectors

Кожен файл у `shared-protocol/test-vectors/` описує один пакет:

```json
{
  "name": "input_two_commands",
  "protocolVersion": 1,
  "hex": "4153 01 20 ...",
  "decoded": {
    "type": "INPUT",
    "header": { "sessionKey": 305419896, "sequence": 17, "ack": 9, "ackBits": 4294967295 },
    "lastSnapshotTick": 120,
    "newestViewTick": 116,
    "firstCommandSeq": 41,
    "commands": [
      { "moveX": 127, "moveY": 0, "aimAngle": 1024, "buttons": 1, "viewTickOffset": 1 },
      { "moveX": 127, "moveY": -127, "aimAngle": 1030, "buttons": 0, "viewTickOffset": 0 }
    ]
  }
}
```

І Java, і C# тести: `encode(decoded) == hex` та `decode(hex) == decoded`. Для квантизації окремі вектори з граничними значеннями (мінімум/максимум діапазону, нуль, від'ємні, значення поза діапазоном → clamp).

## 10. Версіонування

- `version` у заголовку — несумісні зміни; сервер відповідає `CONNECT_DENY(5)` лише на коректно оформлений `CONNECT_REQUEST` старої версії (для зрозумілої помилки в UI).
- Додавання нового типу повідомлення без зміни існуючих — теж підвищення версії (простота важливіша за сумісність у дипломному проєкті).

## Уточнення після реалізації Phase 3

Ці деталі зафіксовано кодом у `protocol-java` і мають так само реалізуватися в C#.

- **Вікно підтверджень — 32 пакети.** Пакет, старший за `ack − 32`, отримувач відкидає як застарілий (`ReceivedPacketTracker`). Відправник вважає пакет загубленим, якщо підтвердження немає 1 с; пізнє підтвердження зменшує лічильник втрат.
- **Снапшот режиму `full` (Phase 4)** — порядок секцій: заголовок (`serverTick 32, baselineTick 32, lastProcessedInput 32, eventFrom 16`) → гравці (`count 3`; `clientIndex 2, entityId 16, posX/posY/velX/velY float32, aim 12, hp 10, state 3`) → вороги (`count 16`; запис: `indexDelta, op 2, generation 6, archetype 4, posX/posY float32, heading float32, hpFraction 16`) → снаряди (`count 16`; `indexDelta, op 2, generation 6, archetype 4, posX/posY float32, heading float32`) → події (`count 8`). З Phase 5 запис гравця і секції змінились — див. нижче.
- **Запис `FULL` містить `generation` і `archetype`** (як `SPAWN`): у режимі `full` клієнт не має baseline, тож кожен запис мусить бути самодостатнім. Сутність, відсутня в повному снапшоті, для клієнта зникла.
- **`indexDelta`** — пропуск від попереднього індексу (перший рахується від −1): `0`+4 біти (0..15), `10`+8 біт (0..255), `11`+16 біт. Біти префікса йдуть у порядку читання (LSB-first).
- **`hpFraction` без квантизації** — `round(fraction × 65535)` у 16 бітах.
- **Коди подій (4 біти):** `1 PROJECTILE_SPAWN`, `2 PROJECTILE_DESPAWN` (зарезервовано під Phase 6), `3 HIT` (`targetIsPlayer 1, targetId 16, damage 12, crit 1`; для гравця `targetId` = `clientIndex`), `4 PLAYER_DOWNED`, `5 PLAYER_REVIVED` (`clientIndex 2`), `6 ENEMY_KILLED` (`enemySlot 16, killerIndex 2`). Невідомий код робить увесь снапшот невалідним — довжину невідомої події не знати.
- **Події в снапшоті** йдуть із номерами `eventFrom, eventFrom+1, …` (u16 по колу), максимум 64 на снапшот; клієнт обробляє лише номери, новіші за вже бачені.
- **Фрагментація** вмикається автоматично, коли снапшот більший за 1180 байт payload. Payload `SNAPSHOT_FRAGMENT`: `serverTick u32, index u8, count u8, дані`; усі фрагменти, крім останнього, мають рівно 1174 байти даних. Межа — 64 фрагменти (≈75 КБ); більший снапшот сервер пропускає з попередженням у лозі.
- **Cookie handshake — 24 байти:** 16 байт HMAC-SHA256(secret, IP ‖ порт ‖ timestamp), обрізаного до 16, плюс 8 байт timestamp (мс, LE). Діє 10 с. Секрет генерується при старті сервера, тож після рестарту старі cookie недійсні.
- **Коди причин розриву:** до описаних додано `10 CLIENT_QUIT` (гравець вийшов сам) і `11 SERVER_FULL` (досягнуто `maxMatches`).
- **`replicationFlags` у CONNECT_ACCEPT** (біт → техніка): 0 quantization, 1 delta, 2 interest management, 3 projectile events, 4 lag compensation, 5 priority. Клієнт за ними вирішує, як розбирати снапшоти.
- **DISCONNECT** відправляється тричі поспіль — він ненадійний, а повторювати його через надійний канал немає сенсу: сесія вже закривається.

## Уточнення після реалізації Phase 5

- **Запис гравця** тепер: `clientIndex 2, entityId 16, posX/posY/velX/velY float32, aim 12, hp 10, maxHp 10, state 3, level 6, xp 16, xpToNext 16`. `maxHp` змінюється апгрейдом, тож клієнт не може вважати його константою.
- **Секція кристалів досвіду (pickups)** — між снарядами і подіями: `count 16`; запис `indexDelta, op 2, generation 6, value 4, posX/posY float32`. `value` — скільки XP дає кристал (1..15).
- **Нові коди подій:** `7 PLAYER_DIED` (`clientIndex 2`; лежав 15 с і ніхто не підняв — до наступної хвилі), `8 HITSCAN` (`ownerIndex 2, aim 12, length u10 × 0,05 м`) — постріл лазера; `length` — до першого влучання або повна дальність, клієнт малює промінь.
- **Формати надійних повідомлень гри** (LE, байтові поля):

| Повідомлення | Вміст |
|---|---|
| `WAVE_STARTED` | `waveNumber u16, startTick u32` |
| `LEVEL_UP_OFFER` | `offerId u16, upgradeId u16 × 3` (`offerId` ≠ 0, наскрізний у матчі) |
| `UPGRADE_APPLIED` | `clientIndex u8, upgradeId u16, newLevel u8` |
| `UPGRADE_CHOICE` | `offerId u16, choiceIndex u8` (0..2); застарілий `offerId` сервер ігнорує |
| `MATCH_END` | `outcome u8` (0 victory, 1 defeat, 2 aborted), `wavesReached u16, durationMillis u64, totalEnemiesKilled u32, totalEnemiesSpawned u32, playerCount u8`, далі на гравця: `clientIndex u8, kills u32, damageDealt u64, damageReceived u64, experienceGained u32, level u8, survivalTimeMillis u64, finalStatus u8` (0 survived, 1 died, 2 disconnected, 3 unknown) |

- **Ідентифікатори апгрейдів:** зброя `1 BOLT, 2 LASER, 3 NOVA, 4 AURA`; пасивні `16 MAX_HP, 17 MOVE_SPEED, 18 MIGHT, 19 HASTE, 20 MAGNET` (до 5 рівнів); `32 HEAL` (+30 HP, без обмежень — ним заповнюється пропозиція, коли все інше на максимумі).
- **Порядок повідомлень при підключенні/перепідключенні:** `MATCH_STATE` → `WAVE_STARTED` поточної хвилі (якщо бій уже йде) → відкрита `LEVEL_UP_OFFER` гравця (якщо є) → `MATCH_END` (якщо матч уже скінчився).
