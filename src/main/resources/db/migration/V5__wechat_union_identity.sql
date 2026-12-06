-- A verified UnionID links platform OpenIDs to one application account.
ALTER TABLE app_user
    ADD COLUMN union_id_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD UNIQUE KEY uk_user_union_id_hash (union_id_hash);
