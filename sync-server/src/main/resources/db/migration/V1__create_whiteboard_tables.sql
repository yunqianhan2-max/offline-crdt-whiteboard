CREATE TABLE room (
    room_id BIGINT NOT NULL AUTO_INCREMENT,
    room_code CHAR(6) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    max_seen_counter BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (room_id),
    CONSTRAINT uq_room_code UNIQUE (room_code),
    CONSTRAINT ck_room_counter CHECK (max_seen_counter >= 0)
) ENGINE=InnoDB;

CREATE TABLE stroke (
    room_id BIGINT NOT NULL,
    stroke_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    device_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_counter BIGINT NOT NULL,
    color_argb INT NOT NULL,
    width FLOAT NOT NULL,
    points JSON NOT NULL,
    PRIMARY KEY (room_id, stroke_id),
    CONSTRAINT fk_stroke_room FOREIGN KEY (room_id) REFERENCES room (room_id) ON DELETE CASCADE,
    CONSTRAINT ck_stroke_counter CHECK (order_counter > 0),
    CONSTRAINT ck_stroke_width CHECK (width > 0),
    CONSTRAINT ck_stroke_points CHECK (JSON_TYPE(points) = 'ARRAY' AND JSON_LENGTH(points) > 0)
) ENGINE=InnoDB;

CREATE TABLE stroke_tombstone (
    room_id BIGINT NOT NULL,
    stroke_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (room_id, stroke_id),
    CONSTRAINT fk_tombstone_room FOREIGN KEY (room_id) REFERENCES room (room_id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE accepted_update (
    room_id BIGINT NOT NULL,
    op_id VARCHAR(56) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payload_hash BINARY(32) NOT NULL,
    accepted_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (room_id, op_id),
    CONSTRAINT fk_accepted_update_room FOREIGN KEY (room_id) REFERENCES room (room_id) ON DELETE CASCADE
) ENGINE=InnoDB;
