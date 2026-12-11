-- V1: початкова схема. Див. docs/DATABASE.md.
-- Flyway-міграції незмінні після застосування: зміни — лише новими файлами V2__..., V3__...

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
CREATE INDEX match_participants_user_idx ON match_participants (user_id, match_id);

CREATE TABLE match_results (
    match_id               uuid PRIMARY KEY REFERENCES matches(id) ON DELETE CASCADE,
    outcome                varchar(16) NOT NULL CHECK (outcome IN ('VICTORY','DEFEAT','ABORTED')),
    waves_reached          int    NOT NULL CHECK (waves_reached >= 0),
    total_enemies_killed   int    NOT NULL CHECK (total_enemies_killed >= 0),
    total_enemies_spawned  int    NOT NULL CHECK (total_enemies_spawned >= total_enemies_killed),
    total_duration_ms      bigint NOT NULL CHECK (total_duration_ms >= 0)
);
