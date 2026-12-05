-- 云健康档案独立于运营/账号资料表；所有正文在严格 DTO 校验后写入 JSON，删除时立即清空。
CREATE TABLE health_record_consent (
    user_id BIGINT NOT NULL PRIMARY KEY,
    accepted TINYINT(1) NOT NULL,
    policy_version VARCHAR(32) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_health_consent_user FOREIGN KEY (user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='独立云处理同意，不随登录自动授予';

CREATE TABLE health_record (
    record_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    profile_json MEDIUMTEXT NULL,
    deleted_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (record_id, user_id),
    KEY ix_health_owner (user_id, deleted_at, updated_at),
    CONSTRAINT fk_health_record_user FOREIGN KEY (user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='按会话主体拥有的档案聚合，删除后正文清空';

-- operation_id 是稳定重试标识；摘要只保存散列，不保存健康正文。
CREATE TABLE health_record_operation (
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    record_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action VARCHAR(16) NOT NULL,
    payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    result_json MEDIUMTEXT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (operation_id, user_id),
    KEY ix_health_op_record (user_id, record_id),
    CONSTRAINT fk_health_op_user FOREIGN KEY (user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='幂等回执；只存公开回执与请求摘要散列';

CREATE TABLE health_record_tombstone (
    record_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    deleted_at DATETIME(6) NOT NULL,
    PRIMARY KEY (record_id, user_id),
    CONSTRAINT fk_health_tombstone_user FOREIGN KEY (user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='删除后的最小标记，阻止旧写入或导入复活';
