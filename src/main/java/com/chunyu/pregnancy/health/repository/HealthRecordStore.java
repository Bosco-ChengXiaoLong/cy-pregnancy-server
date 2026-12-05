package com.chunyu.pregnancy.health.repository;

import com.chunyu.pregnancy.health.dto.CloudDtos;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 所有 SQL 都按会话 user_id 限定；不提供脱离归属的查询。 */
@Repository
public class HealthRecordStore {
  private final JdbcTemplate jdbc;
  private final ObjectMapper json;

  public HealthRecordStore(JdbcTemplate jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  public boolean consentAccepted(long userId) {
    List<Integer> values = jdbc.query(
        "SELECT accepted FROM health_record_consent WHERE user_id=?",
        (rs, rowNum) -> rs.getInt(1), userId);
    return !values.isEmpty() && Integer.valueOf(1).equals(values.get(0));
  }

  public String policyVersion(long userId) {
    List<String> versions = jdbc.query(
        "SELECT policy_version FROM health_record_consent WHERE user_id=?",
        (rs, rowNum) -> rs.getString(1), userId);
    return versions.isEmpty() ? "" : versions.get(0);
  }

  public void saveConsent(long userId, boolean accepted, String policyVersion) {
    jdbc.update("DELETE FROM health_record_consent WHERE user_id=?", userId);
    jdbc.update(
        "INSERT INTO health_record_consent(user_id,accepted,policy_version,updated_at) VALUES(?,?,?,?)",
        userId, accepted ? 1 : 0, policyVersion, Timestamp.from(Instant.now()));
  }

  public CloudDtos.HealthRecord find(long userId, String id) {
    return jdbc.query(
        "SELECT r.record_id,r.revision,r.profile_json FROM health_record r "
            + "WHERE r.user_id=? AND r.record_id=? AND r.deleted_at IS NULL "
            + "AND NOT EXISTS (SELECT 1 FROM health_record_tombstone t "
            + "WHERE t.user_id=r.user_id AND t.record_id=r.record_id)",
        rs -> {
          if (!rs.next()) {
            return null;
          }
          return new CloudDtos.HealthRecord(
              rs.getString(1),
              rs.getLong(2),
              parseProfile(rs.getString(3)));
        },
        userId, id);
  }

  public List<CloudDtos.HealthRecord> list(long userId, int offset, int limit) {
    return jdbc.query(
        "SELECT r.record_id,r.revision,r.profile_json FROM health_record r "
            + "WHERE r.user_id=? AND r.deleted_at IS NULL "
            + "AND NOT EXISTS (SELECT 1 FROM health_record_tombstone t "
            + "WHERE t.user_id=r.user_id AND t.record_id=r.record_id) "
            + "ORDER BY r.updated_at DESC,r.record_id ASC LIMIT ? OFFSET ?",
        (rs, rowNum) -> new CloudDtos.HealthRecord(
            rs.getString(1), rs.getLong(2), parseProfile(rs.getString(3))),
        userId, limit, offset);
  }

  public int count(long userId) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM health_record r WHERE r.user_id=? AND r.deleted_at IS NULL "
            + "AND NOT EXISTS (SELECT 1 FROM health_record_tombstone t "
            + "WHERE t.user_id=r.user_id AND t.record_id=r.record_id)",
        Integer.class, userId);
  }

  public boolean tombstoneExists(long userId, String id) {
    Integer count = jdbc.queryForObject(
        "SELECT COUNT(*) FROM health_record_tombstone WHERE user_id=? AND record_id=?",
        Integer.class, userId, id);
    return count != null && count > 0;
  }

  public boolean insertNew(
      long userId, String id, long revision, CloudDtos.CloudProfile profile) {
    return jdbc.update(
        "INSERT INTO health_record(record_id,user_id,revision,profile_json,deleted_at,created_at,updated_at) "
            + "VALUES(?,?,?,?,NULL,?,?)",
        id, userId, revision, serialize(profile), Timestamp.from(Instant.now()),
        Timestamp.from(Instant.now())) == 1;
  }

  /** revision=0 用于首次导入；条件 UPDATE 同时确保未删除。 */
  public boolean insertIfAbsent(
      long userId, String id, long revision, CloudDtos.CloudProfile profile) {
    return jdbc.update(
        "INSERT INTO health_record(record_id,user_id,revision,profile_json,deleted_at,created_at,updated_at) "
            + "SELECT ?,?,?,?,NULL,?,? FROM DUAL WHERE NOT EXISTS "
            + "(SELECT 1 FROM health_record WHERE user_id=? AND record_id=?)",
        id, userId, revision, serialize(profile), Timestamp.from(Instant.now()),
        Timestamp.from(Instant.now()), userId, id) == 1;
  }

  public boolean updateIfRevision(
      long userId, String id, long expected, long next, CloudDtos.CloudProfile profile) {
    return jdbc.update(
        "UPDATE health_record SET revision=?,profile_json=?,updated_at=? "
            + "WHERE user_id=? AND record_id=? AND revision=? AND deleted_at IS NULL",
        next, serialize(profile), Timestamp.from(Instant.now()), userId, id, expected) == 1;
  }

  public boolean softDelete(long userId, String id, long expected) {
    Instant now = Instant.now();
    int updated = jdbc.update(
        "UPDATE health_record SET profile_json=NULL,deleted_at=?,updated_at=? "
            + "WHERE user_id=? AND record_id=? AND revision=? AND deleted_at IS NULL",
        Timestamp.from(now), Timestamp.from(now), userId, id, expected);
    if (updated > 0) {
      jdbc.update(
          "INSERT IGNORE INTO health_record_tombstone(record_id,user_id,deleted_at) VALUES(?,?,?)",
          id, userId, Timestamp.from(now));
      // 幂等保存回执可能包含同一档案快照；删除时同步清除副本，避免经备份/恢复留下正文。
      jdbc.update(
          "UPDATE health_record_operation SET result_json=NULL WHERE user_id=? AND record_id=?",
          userId,
          id);
    }
    return updated > 0;
  }

  public boolean operationExists(long userId, String operationId) {
    Integer count = jdbc.queryForObject(
        "SELECT COUNT(*) FROM health_record_operation WHERE user_id=? AND operation_id=?",
        Integer.class, userId, operationId);
    return count != null && count > 0;
  }

  public String operationHash(long userId, String operationId) {
    return jdbc.queryForObject(
        "SELECT payload_hash FROM health_record_operation WHERE user_id=? AND operation_id=?",
        String.class, userId, operationId);
  }

  public CloudDtos.HealthRecord operationResult(long userId, String operationId) {
    String result = jdbc.queryForObject(
        "SELECT result_json FROM health_record_operation WHERE user_id=? AND operation_id=?",
        String.class, userId, operationId);
    return result == null ? null : parseResult(result);
  }

  public void recordResult(
      long userId, String operationId, String recordId, String action,
      String payloadHash, CloudDtos.HealthRecord result) {
    jdbc.update("DELETE FROM health_record_operation WHERE user_id=? AND operation_id=?",
        userId, operationId);
    jdbc.update(
        "INSERT INTO health_record_operation(operation_id,user_id,record_id,action,payload_hash,result_json,created_at) "
            + "VALUES(?,?,?,?,?,?,?)",
        operationId,
        userId,
        recordId,
        action,
        payloadHash,
        result == null ? null : serialize(result),
        Timestamp.from(Instant.now()));
  }

  private String serialize(Object value) {
    try {
      return json.writeValueAsString(value);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("health payload serialization failed", ex);
    }
  }

  private CloudDtos.CloudProfile parseProfile(String value) {
    try {
      return json.readValue(value, CloudDtos.CloudProfile.class);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("health payload deserialization failed", ex);
    }
  }

  private CloudDtos.HealthRecord parseResult(String value) {
    try {
      return json.readValue(value, CloudDtos.HealthRecord.class);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("health result deserialization failed", ex);
    }
  }
}
