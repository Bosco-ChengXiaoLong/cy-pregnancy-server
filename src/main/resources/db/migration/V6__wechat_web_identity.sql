CREATE TABLE wechat_web_identity (
    app_id VARCHAR(64) NOT NULL,
    subject_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    union_id_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    user_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (app_id, subject_hash),
    KEY ix_web_identity_user (user_id),
    CONSTRAINT fk_web_identity_user FOREIGN KEY (user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='已验证的网站微信身份绑定';