-- V3: золото, предмети і спорядження героїв. Див. docs/GAME_DESIGN.md, етап 3.

ALTER TABLE player_profiles ADD COLUMN gold bigint NOT NULL DEFAULT 0 CHECK (gold >= 0);

ALTER TABLE match_participants ADD COLUMN gold_gained int NOT NULL DEFAULT 0 CHECK (gold_gained >= 0);
ALTER TABLE match_results      ADD COLUMN chest_gold  int NOT NULL DEFAULT 0 CHECK (chest_gold >= 0);

-- Купити один предмет двічі неможливо: так каже первинний ключ.
CREATE TABLE player_items (
    user_id    uuid        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    item       varchar(32) NOT NULL,
    bought_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, item)
);

-- Одягти можна лише своє: зовнішні ключі ведуть на куплені предмети. NULL — нічого не вдягнено.
CREATE TABLE player_loadouts (
    user_id  uuid        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    hero     varchar(16) NOT NULL CHECK (hero IN ('KNIGHT', 'ARCHER', 'MAGE', 'DWARF')),
    weapon   varchar(32),
    amulet   varchar(32),
    PRIMARY KEY (user_id, hero),
    FOREIGN KEY (user_id, weapon) REFERENCES player_items (user_id, item),
    FOREIGN KEY (user_id, amulet) REFERENCES player_items (user_id, item)
);

-- Журнал: звідки взявся баланс. Сума рядків гравця завжди дорівнює player_profiles.gold.
CREATE TABLE gold_transactions (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id     uuid        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    amount      bigint      NOT NULL CHECK (amount <> 0),
    match_id    uuid REFERENCES matches(id) ON DELETE SET NULL,
    item        varchar(32),
    created_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (user_id, match_id)
);
