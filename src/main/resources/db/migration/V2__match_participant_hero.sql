-- V2: герой, за якого гравець зіграв матч. До цього всі грали однаковим персонажем із луком.
ALTER TABLE match_participants
    ADD COLUMN hero varchar(16) NOT NULL DEFAULT 'ARCHER'
        CHECK (hero IN ('KNIGHT', 'ARCHER', 'MAGE', 'DWARF'));
