ALTER TABLE room
    MODIFY COLUMN room_code CHAR(6) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN canvas_parent_id BIGINT,
    ADD COLUMN canvas_position BIGINT,
    ADD CONSTRAINT fk_canvas_parent FOREIGN KEY (canvas_parent_id) REFERENCES room (room_id) ON DELETE CASCADE,
    ADD CONSTRAINT uq_canvas_position UNIQUE (canvas_parent_id, canvas_position);

CREATE TABLE canvas_page_batch (
    room_id BIGINT NOT NULL,
    batch_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    first_page_id BIGINT NOT NULL,
    PRIMARY KEY (room_id, batch_id),
    CONSTRAINT fk_canvas_batch_room FOREIGN KEY (room_id) REFERENCES room (room_id) ON DELETE CASCADE
) ENGINE=InnoDB;
