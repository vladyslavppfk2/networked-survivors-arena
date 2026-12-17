# База даних PostgreSQL

## 1. Що зберігаємо і коли

| Дані | Де живуть | Коли пишуться в БД |
|---|---|---|
| Користувачі, хеші паролів, refresh-токени | PostgreSQL | реєстрація / логін / refresh |
| Профіль, рівень, досвід, розблокування | PostgreSQL | після валідованого результату матчу |
| Матч (метадані) | PostgreSQL | створення при старті лобі (`ALLOCATED`), оновлення при результаті |
| Учасники матчу та їхня статистика | PostgreSQL | один раз, після матчу, в одній транзакції |
| Лобі | пам'ять backend | ніколи (ADR-012) |
| Позиції, вороги, снаряди, снапшоти, історія для lag compensation | пам'ять game server | **ніколи** |
| Метрики експериментів | CSV/JSON файли | під час експериментів (не в БД — простіше аналізувати й версіонувати) |

## 2. ER-діаграма

```mermaid
erDiagram
    users ||--|| player_profiles : has
    users ||--|| player_stats : has
    users ||--o{ refresh_tokens : owns
    users ||--o{ player_unlocks : unlocked
    users ||--o{ player_items : bought
    users ||--o{ player_loadouts : "wears (per hero)"
    player_items ||--o{ player_loadouts : "weapon, amulet"
    users ||--o{ hero_progress : "levels up (per hero)"
    users ||--o{ gold_transactions : "earned and spent"
    matches ||--o{ gold_transactions : rewards
    unlockables ||--o{ player_unlocks : "is unlocked by"
    matches ||--o{ match_participants : includes
    users ||--o{ match_participants : plays
    matches ||--o| match_results : "has (after validation)"

    users {
        uuid id PK
        varchar username
        varchar email
        varchar password_hash
        timestamptz created_at
        timestamptz last_login_at
    }
    player_profiles {
        uuid user_id PK,FK
        varchar display_name
        bigint experience
        int level
        bigint gold
        timestamptz updated_at
    }
    player_stats {
        uuid user_id PK,FK
        int matches_played
        int matches_won
        bigint total_kills
        bigint total_damage_dealt
        bigint best_survival_ms
    }
    refresh_tokens {
        uuid id PK
        uuid user_id FK
        bytea token_hash
        timestamptz expires_at
        timestamptz revoked_at
    }
    unlockables {
        varchar code PK
        varchar kind
        int required_level
    }
    player_unlocks {
        uuid user_id PK,FK
        varchar unlockable_code PK,FK
        timestamptz unlocked_at
    }
    matches {
        uuid id PK
        varchar status
        varchar difficulty
        varchar server_version
        smallint protocol_version
        timestamptz created_at
        timestamptz started_at
        timestamptz finished_at
        bigint duration_ms
    }
    match_participants {
        uuid match_id PK,FK
        uuid user_id PK,FK
        smallint slot_index
        int kills
        bigint damage_dealt
        bigint damage_received
        int experience_gained
        int gold_gained
        bigint survival_time_ms
        varchar final_status
    }
    match_results {
        uuid match_id PK,FK
        varchar outcome
        int waves_reached
        int total_enemies_killed
        int total_enemies_spawned
        bigint total_duration_ms
        int chest_gold
    }
    player_items {
        uuid user_id PK,FK
        varchar item PK
        timestamptz bought_at
    }
    player_loadouts {
        uuid user_id PK,FK
        varchar hero PK
        varchar weapon FK
        varchar amulet FK
    }
    hero_progress {
        uuid user_id PK,FK
        varchar hero PK
        bigint experience
        int talents
    }
    gold_transactions {
        bigint id PK
        uuid user_id FK
        bigint amount
        uuid match_id FK
        varchar item
        timestamptz created_at
    }
```

`matches` — метадані життєвого циклу (є з моменту створення), `match_results` — підсумок, що з'являється **лише після валідації** звіту game server-а. Розділення дозволяє відрізнити «матч не завершився/звіт відхилено» від «завершився».

`player_stats` — свідома денормалізація: агрегати оновлюються в тій самій транзакції, що й результат, щоб профіль читався одним запитом. Їх завжди можна перерахувати з `match_participants` (є адмін-скрипт перевірки).

## 3. Міграція `V1__init.sql` (проєкт)

```sql
CREATE TABLE users (
    id             uuid PRIMARY KEY,
    username       varchar(32)  NOT NULL,
    email          varchar(254) NOT NULL,
    password_hash  varchar(100) NOT NULL,
    created_at     timestamptz  NOT NULL DEFAULT now(),
    last_login_at  timestamptz,
    CONSTRAINT users_username_format CHECK (username ~ '^[A-Za-z0-9_]{3,32}$')
);
CREATE UNIQUE INDEX users_username_lower_uq ON users (lower(username));
CREATE UNIQUE INDEX users_email_lower_uq    ON users (lower(email));

CREATE TABLE player_profiles (
    user_id       uuid PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    display_name  varchar(32) NOT NULL,
    experience    bigint      NOT NULL DEFAULT 0 CHECK (experience >= 0),
    level         int         NOT NULL DEFAULT 1 CHECK (level >= 1),
    updated_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE player_stats (
    user_id             uuid PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    matches_played      int    NOT NULL DEFAULT 0,
    matches_won         int    NOT NULL DEFAULT 0,
    total_kills         bigint NOT NULL DEFAULT 0,
    total_damage_dealt  bigint NOT NULL DEFAULT 0,
    best_survival_ms    bigint NOT NULL DEFAULT 0
);

CREATE TABLE refresh_tokens (
    id          uuid PRIMARY KEY,
    user_id     uuid        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token_hash  bytea       NOT NULL UNIQUE,      -- SHA-256 від випадкового токена
    created_at  timestamptz NOT NULL DEFAULT now(),
    expires_at  timestamptz NOT NULL,
    revoked_at  timestamptz
);
CREATE INDEX refresh_tokens_user_idx ON refresh_tokens (user_id) WHERE revoked_at IS NULL;

CREATE TABLE unlockables (
    code            varchar(48) PRIMARY KEY,
    kind            varchar(16) NOT NULL CHECK (kind IN ('CHARACTER','WEAPON','ABILITY')),
    required_level  int         NOT NULL CHECK (required_level >= 1)
);

CREATE TABLE player_unlocks (
    user_id          uuid        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    unlockable_code  varchar(48) NOT NULL REFERENCES unlockables(code),
    unlocked_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, unlockable_code)
);

CREATE TABLE matches (
    id                uuid PRIMARY KEY,
    status            varchar(16) NOT NULL
                      CHECK (status IN ('ALLOCATED','RUNNING','FINISHED','ABORTED','REJECTED')),
    difficulty        varchar(16) NOT NULL DEFAULT 'NORMAL',
    server_version    varchar(32) NOT NULL,
    protocol_version  smallint    NOT NULL,
    created_at        timestamptz NOT NULL DEFAULT now(),
    started_at        timestamptz,
    finished_at       timestamptz,
    duration_ms       bigint CHECK (duration_ms >= 0),
    CONSTRAINT matches_time_order CHECK (finished_at IS NULL OR started_at IS NULL OR finished_at >= started_at)
);
CREATE INDEX matches_finished_idx ON matches (finished_at DESC) WHERE status = 'FINISHED';

CREATE TABLE match_participants (
    match_id           uuid     NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
    user_id            uuid     NOT NULL REFERENCES users(id),
    slot_index         smallint NOT NULL CHECK (slot_index BETWEEN 0 AND 3),
    kills              int      NOT NULL DEFAULT 0 CHECK (kills >= 0),
    damage_dealt       bigint   NOT NULL DEFAULT 0 CHECK (damage_dealt >= 0),
    damage_received    bigint   NOT NULL DEFAULT 0 CHECK (damage_received >= 0),
    experience_gained  int      NOT NULL DEFAULT 0 CHECK (experience_gained >= 0),
    survival_time_ms   bigint   NOT NULL DEFAULT 0 CHECK (survival_time_ms >= 0),
    final_status       varchar(16) NOT NULL DEFAULT 'UNKNOWN'
                       CHECK (final_status IN ('SURVIVED','DIED','DISCONNECTED','UNKNOWN')),
    PRIMARY KEY (match_id, user_id),
    UNIQUE (match_id, slot_index)
);
-- V2__match_participant_hero.sql додає сюди: hero varchar(16) NOT NULL DEFAULT 'ARCHER'
CREATE INDEX match_participants_user_idx ON match_participants (user_id, match_id);

CREATE TABLE match_results (
    match_id               uuid PRIMARY KEY REFERENCES matches(id) ON DELETE CASCADE,
    outcome                varchar(16) NOT NULL CHECK (outcome IN ('VICTORY','DEFEAT','ABORTED')),
    waves_reached          int    NOT NULL CHECK (waves_reached >= 0),
    total_enemies_killed   int    NOT NULL CHECK (total_enemies_killed >= 0),
    total_enemies_spawned  int    NOT NULL CHECK (total_enemies_spawned >= total_enemies_killed),
    total_duration_ms      bigint NOT NULL CHECK (total_duration_ms >= 0)
);
```

Учасники вставляються **при створенні матчу** (roster з лобі, нульова статистика) — тому game server не може «додати» стороннього користувача: звіт лише оновлює існуючі рядки.

### Міграція `V3__gold_and_gear.sql`

- `player_profiles.gold` з `CHECK (gold >= 0)` — баланс. `gold_transactions` — журнал: сума рядків гравця завжди дорівнює балансу. `UNIQUE (user_id, match_id)` не дає нарахувати за один матч двічі.
- `player_items` — куплене. Первинний ключ `(user_id, item)` робить повторну купівлю неможливою.
- `player_loadouts` — що вдягнено на кожного героя. Зовнішні ключі ведуть на `player_items`, тож одягти чуже не дасть сама база.
- Каталогу предметів у базі немає: назви, ціни й дія — у коді (`protocol/Gear`, `sim/WeaponStats`), бо змінюються разом із ним.

Купівля — одна транзакція: `INSERT … ON CONFLICT DO NOTHING` у `player_items`, потім `UPDATE … SET gold = gold - ціна WHERE gold >= ціна`. Якщо будь-який крок не змінив жодного рядка, усе відкочується. Це перевірено десятьма одночасними запитами (ShopApiTest).

### Міграція `V4__hero_talents.sql`

- `hero_progress` — досвід кожного героя окремо і його дерево прокачки (бітова маска, `CHECK (talents < 32768)` — 15 вузлів). Рядок з'являється після першого матчу героєм або першої зміни дерева; немає рядка — рівень 1 і порожнє дерево.
- Рівень у базі не зберігається: він рахується з досвіду (`Talents.level`), тож розійтися нема чому.
- Досвід героя додається в тій самій транзакції, що й прийом звіту про матч, тож повторний звіт не подвоїть його. Зміна дерева блокує рядок (`SELECT … FOR UPDATE`) і перевіряє маску проти рівня.

UUID генеруються в застосунку (UUIDv7 — впорядковані за часом, краще для B-tree індексів).

## 4. Типові запити та індекси

| Запит | Індекс |
|---|---|
| Логін за username/email без урахування регістру | `users_*_lower_uq` |
| Історія матчів гравця (пагінація) | `match_participants_user_idx` + PK `matches` |
| Останні завершені матчі | `matches_finished_idx` |
| Профіль + статистика | PK `player_profiles`, `player_stats` |

## 5. Транзакція збереження результату

1. `SELECT … FROM matches WHERE id = ? FOR UPDATE` — статус має бути `ALLOCATED` або `RUNNING` (інакше — ідемпотентна відповідь `200` для того самого звіту або `409`).
2. Валідація (див. [BACKEND_API.md](BACKEND_API.md) §5).
3. `UPDATE match_participants` для кожного учасника; `INSERT match_results`; `UPDATE matches SET status='FINISHED', …`.
4. `UPDATE player_profiles` (досвід, рівень), `UPDATE player_stats`, `INSERT player_unlocks … ON CONFLICT DO NOTHING` для нових розблокувань.
5. Золото кожному учаснику: `match_participants.gold_gained`, рядок у `gold_transactions`, `UPDATE player_profiles SET gold = gold + ?`.

Усе — одна транзакція рівня `READ COMMITTED` з блокуванням рядка матчу.

## 6. Пул з'єднань і середовища

- HikariCP (вбудований у Spring Boot), розмір пулу 10 — навантаження мізерне.
- Flyway запускається при старті backend; `ddl-auto = validate` (Hibernate лише перевіряє схему).
- Інтеграційні тести — Testcontainers PostgreSQL тієї ж версії, що в Docker Compose.
