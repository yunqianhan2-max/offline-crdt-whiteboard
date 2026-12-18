CREATE TABLE accepted_object_update (
  seq BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  room_id BIGINT NOT NULL,
  device_id CHAR(36) CHARACTER SET ascii NOT NULL,
  counter BIGINT NOT NULL,
  object_id CHAR(36) CHARACTER SET ascii NOT NULL,
  is_create BOOLEAN NOT NULL,
  payload MEDIUMTEXT NOT NULL,
  UNIQUE KEY uq_object_operation (room_id, device_id, counter),
  KEY ix_object_room_seq (room_id, seq),
  KEY ix_object_creation (room_id, object_id, is_create),
  FOREIGN KEY (room_id) REFERENCES room(room_id) ON DELETE CASCADE
);
