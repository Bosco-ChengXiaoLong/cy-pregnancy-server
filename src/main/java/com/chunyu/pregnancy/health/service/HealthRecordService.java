package com.chunyu.pregnancy.health.service;

import com.chunyu.pregnancy.common.exception.BizException;
import com.chunyu.pregnancy.common.util.DigestUtils;
import com.chunyu.pregnancy.health.dto.CloudDtos;
import com.chunyu.pregnancy.health.repository.HealthRecordStore;
import com.chunyu.pregnancy.health.validate.RecordValidator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 云档案业务层：事务内完成授权、版本、归属、幂等和落库；不记录健康正文日志。 */
@Service
public class HealthRecordService {
  private static final String POLICY_VERSION = "health-records-v2";
  private static final int MAX_BODY_BYTES = 512 * 1024;

  private final HealthRecordStore store;
  private final ObjectMapper json;

  public HealthRecordService(HealthRecordStore store, ObjectMapper json) {
    this.store = store;
    this.json = json;
  }

  private static BizException forbidden() {
    return new BizException(403, "CLOUD_CONSENT_REQUIRED", "请先确认云存储用途与处理范围");
  }

  private static BizException missing() {
    return new BizException(404, "RECORD_NOT_FOUND", "档案不存在");
  }

  private static BizException conflict() {
    return new BizException(409, "REVISION_CONFLICT", "档案已被其他设备更新，请刷新后重试");
  }

  private boolean hasCurrentConsent(long userId) {
    return store.consentAccepted(userId)
        && POLICY_VERSION.equals(store.policyVersion(userId));
  }

  private void requireReadConsent(long userId) {
    if (!hasCurrentConsent(userId)) throw forbidden();
  }

  private void requireWriteConsent(long userId) {
    requireReadConsent(userId);
  }

  @Transactional(readOnly = true)
  public CloudDtos.ConsentResponse consent(long userId) {
    boolean accepted = hasCurrentConsent(userId);
    return new CloudDtos.ConsentResponse(accepted, accepted ? POLICY_VERSION : "");
  }

  @Transactional
  public CloudDtos.ConsentResponse updateConsent(long userId, CloudDtos.ConsentRequest request) {
    RecordValidator.consent(request);
    store.saveConsent(userId, Boolean.TRUE.equals(request.accepted), POLICY_VERSION);
    return consent(userId);
  }

  @Transactional(readOnly = true)
  public CloudDtos.ListResponse list(long userId, int offset, int limit) {
    requireReadConsent(userId);
    if (offset < 0 || limit < 1 || limit > 20) {
      throw new BizException(422, "VALIDATION_FAILED", "分页参数无效");
    }
    List<CloudDtos.HealthRecord> items = store.list(userId, offset, limit + 1);
    boolean hasMore = items.size() > limit;
    if (hasMore) {
      items = items.subList(0, limit);
    }
    return new CloudDtos.ListResponse(items, hasMore);
  }

  /** 仅供已通过内部后台专用凭据的只读服务调用；不依赖用户会话授权状态。 */
  @Transactional(readOnly = true)
  public CloudDtos.ListResponse adminList(long userId, int offset, int limit) {
    if (offset < 0 || limit < 1 || limit > 20) {
      throw new BizException(422, "VALIDATION_FAILED", "分页参数无效");
    }
    List<CloudDtos.HealthRecord> items = store.list(userId, offset, limit + 1);
    boolean hasMore = items.size() > limit;
    if (hasMore) items = items.subList(0, limit);
    return new CloudDtos.ListResponse(items, hasMore);
  }

  @Transactional(readOnly = true)
  public CloudDtos.HealthRecord get(long userId, String id) {
    requireReadConsent(userId);
    CloudDtos.HealthRecord record = store.find(userId, id);
    if (record == null) {
      throw missing();
    }
    return record;
  }

  @Transactional(readOnly = true)
  public CloudDtos.HealthRecord exportRecord(long userId, String id) {
    return get(userId, id);
  }

  @Transactional
  public CloudDtos.HealthRecord save(long userId, CloudDtos.SaveRequest request, byte[] rawBody) {
    RecordValidator.save(request);
    checkBodySize(rawBody);
    requireWriteConsent(userId);
    String id = request.profile.id;
    long expected = request.expectedRevision;
    if (store.tombstoneExists(userId, id)) {
      throw conflict();
    }
    String hash = hash(rawBody);
    if (store.operationExists(userId, request.operationId)) {
      if (!hash.equals(store.operationHash(userId, request.operationId))) {
        throw conflict();
      }
      CloudDtos.HealthRecord replay = store.operationResult(userId, request.operationId);
      if (replay != null) {
        return replay;
      }
    }
    CloudDtos.HealthRecord current = store.find(userId, id);
    if (expected == 0) {
      if (current != null) {
        throw conflict();
      }
      ensureRecordResult(userId, request.operationId, request.profile, hash, id, 1L,
          () -> store.insertNew(userId, id, 1L, request.profile));
    } else {
      if (current == null) {
        throw missing();
      }
      if (current.revision != expected) {
        throw conflict();
      }
      ensureRecordResult(userId, request.operationId, request.profile, hash, id,
          expected + 1, () -> store.updateIfRevision(userId, id, expected, expected + 1, request.profile));
    }
    return store.find(userId, id);
  }

  @Transactional
  public CloudDtos.HealthRecord importRecord(
      long userId, CloudDtos.ImportRequest request, byte[] rawBody) {
    RecordValidator.importRequest(request);
    checkBodySize(rawBody);
    requireWriteConsent(userId);
    String id = request.profile.id;
    if (store.tombstoneExists(userId, id)) {
      throw conflict();
    }
    String hash = hash(rawBody);
    if (store.operationExists(userId, request.operationId)) {
      if (!hash.equals(store.operationHash(userId, request.operationId))) {
        throw conflict();
      }
      CloudDtos.HealthRecord replay = store.operationResult(userId, request.operationId);
      if (replay == null) {
        throw missing();
      }
      return replay;
    }
    // Import is create-only. A newer or unrelated cloud record must be explicitly reviewed;
    // it is never overwritten and the stale import is never acknowledged as saved.
    if (store.find(userId, id) != null) {
      throw conflict();
    }
    if (!store.insertIfAbsent(userId, id, 1L, request.profile)) {
      // A concurrent create won after the read above. Do not create an operation receipt.
      throw conflict();
    }
    store.recordResult(
        userId,
        request.operationId,
        id,
        "import",
        hash,
        new CloudDtos.HealthRecord(id, 1L, request.profile));
    return store.find(userId, id);
  }

  @Transactional
  public CloudDtos.DeleteResponse delete(
      long userId, String id, long revision, String operationId) {
    requireWriteConsent(userId);
    if (!isUuid(operationId) || revision < 1) {
      throw new BizException(422, "VALIDATION_FAILED", "删除参数无效");
    }
    String hash = DigestUtils.sha256(userId + "|" + id + "|" + revision + "|" + operationId);
    if (store.operationExists(userId, operationId)) {
      if (!hash.equals(store.operationHash(userId, operationId))) {
        throw conflict();
      }
      return new CloudDtos.DeleteResponse(id, true);
    }
    if (store.find(userId, id) == null) {
      throw missing();
    }
    if (!store.softDelete(userId, id, revision)) {
      throw conflict();
    }
    store.recordResult(userId, operationId, id, "delete", hash, null);
    return new CloudDtos.DeleteResponse(id, true);
  }

  private void ensureRecordResult(
      long userId,
      String operationId,
      CloudDtos.CloudProfile profile,
      String hash,
      String id,
      long revision,
      java.util.function.BooleanSupplier write) {
    if (!write.getAsBoolean()) {
      throw conflict();
    }
    store.recordResult(
        userId, operationId, id, "save", hash,
        new CloudDtos.HealthRecord(id, revision, profile));
  }

  private void checkBodySize(byte[] rawBody) {
    if (rawBody == null || rawBody.length > MAX_BODY_BYTES) {
      throw new BizException(413, "PAYLOAD_TOO_LARGE", "请求内容过大");
    }
  }

  private String hash(byte[] rawBody) {
    try {
      JsonNode tree;
      try {
        tree = json.readTree(rawBody);
      } catch (IOException ex) {
        throw new BizException(422, "VALIDATION_FAILED", "请求字段缺失或格式无效");
      }
      return DigestUtils.sha256(json.writeValueAsString(tree));
    } catch (JsonProcessingException ex) {
      throw new BizException(422, "VALIDATION_FAILED", "请求字段缺失或格式无效");
    }
  }

  private static boolean isUuid(String value) {
    return value != null
        && value.matches("^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");
  }
}
