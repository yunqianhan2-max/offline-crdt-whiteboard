CREATE TABLE room_visit (
    seq BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    room_id BIGINT NOT NULL,
    visit_id CHAR(36) CHARACTER SET ascii NOT NULL,
    nickname VARCHAR(24) NOT NULL,
    avatar TINYINT NOT NULL,
    UNIQUE (room_id, visit_id),
    INDEX (room_id, seq),
    FOREIGN KEY (room_id) REFERENCES room(room_id) ON DELETE CASCADE
);
