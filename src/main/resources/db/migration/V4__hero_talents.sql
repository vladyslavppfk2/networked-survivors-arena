-- V4: досвід кожного героя окремо і його дерево прокачки. Див. docs/GAME_DESIGN.md, етап 4.

-- Рядок з'являється, коли гравець уперше зіграв героєм або змінив його дерево.
-- talents — бітова маска відкритих вузлів (protocol/Talents.java); що вони дають, знає game server.
CREATE TABLE hero_progress (
    user_id     uuid        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    hero        varchar(16) NOT NULL CHECK (hero IN ('KNIGHT', 'ARCHER', 'MAGE', 'DWARF')),
    experience  bigint      NOT NULL DEFAULT 0 CHECK (experience >= 0),
    talents     int         NOT NULL DEFAULT 0 CHECK (talents >= 0 AND talents < 32768),
    PRIMARY KEY (user_id, hero)
);
