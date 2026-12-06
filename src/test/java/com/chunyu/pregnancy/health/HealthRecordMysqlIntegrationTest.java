package com.chunyu.pregnancy.health;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.chunyu.pregnancy.integration.wechat.WechatGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 显式隔离 MySQL 集成测试：连接测试替身账号和虚构数据库，不读取任何生产配置或秘密。
 * 仅当 RUN_MYSQL_IT=true 且 DB_URL 指向 cy_pregnancy_health_test 时运行；清理前再次校验库名。
 */
@EnabledIfEnvironmentVariable(named = "RUN_MYSQL_IT", matches = "true")
@ActiveProfiles("test")
@SpringBootTest(
    properties = {
      "spring.datasource.url=${DB_URL:}",
      "spring.datasource.username=${DB_USERNAME:}",
      "spring.datasource.password=${DB_PASSWORD:}",
      "app.jwt.secret=integration-test-only-secret-with-at-least-32-bytes",
      "app.wechat.app-id=test-app-id",
      "app.wechat.secret=test-secret",
      "ADMIN_READ_KEY=integration-internal-read-only-secret-32-bytes"
    })
@AutoConfigureMockMvc
class HealthRecordMysqlIntegrationTest {
  private static final String DATABASE = "cy_pregnancy_health_test";
  private static final String OWNER = "11111111-1111-4111-8111-111111111111";
  private static final String RECORD = "22222222-2222-4222-8222-222222222222";
  private static final String BASIS = "33333333-3333-4333-8333-333333333333";
  private static final String OBSERVATION = "55555555-5555-4555-8555-555555555555";
  private static final String APPOINTMENT = "66666666-6666-4666-8666-666666666666";

  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper json;
  @MockBean WechatGateway wechat;

  @BeforeEach
  void requireIsolatedDatabaseAndClearOnlyIt() {
    String url = System.getenv("DB_URL");
    assertThat(url).as("DB_URL must be explicitly set for isolated integration tests").isNotBlank();
    assertThat(url).contains("/" + DATABASE + "?");
    assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo(DATABASE);
    jdbc.update("DELETE FROM health_record_operation");
    jdbc.update("DELETE FROM health_record_tombstone");
    jdbc.update("DELETE FROM health_record");
    jdbc.update("DELETE FROM health_record_consent");
    jdbc.update("DELETE FROM auth_session");
    jdbc.update("DELETE FROM app_user");
    org.mockito.Mockito.when(wechat.exchangeMiniIdentity("alice-code"))
        .thenReturn(new com.chunyu.pregnancy.integration.wechat.WechatIdentity(
            "synthetic-alice-not-a-real-account", null));
    org.mockito.Mockito.when(wechat.exchangeMiniIdentity("bob-code"))
        .thenReturn(new com.chunyu.pregnancy.integration.wechat.WechatIdentity(
            "synthetic-bob-not-a-real-account", null));
  }

  @Test
  void consentOwnershipIdempotencyConflictAndNoStoreAreEnforced() throws Exception {
    String alice = bearer("alice-code", "alice-installation");
    String bob = bearer("bob-code", "bob-installation");
    String profile = profileJson(OWNER);
    String op = UUID.randomUUID().toString();

    mvc.perform(post("/api/v1/health-records").header("Authorization", alice)
            .contentType(MediaType.APPLICATION_JSON).content(saveJson(op, 0, profile)))
        .andExpect(status().isForbidden()).andExpect(header().string("Cache-Control", "no-store"));
    mvc.perform(get("/api/v1/health-records").header("Authorization", alice))
        .andExpect(status().isForbidden()).andExpect(header().string("Cache-Control", "no-store"));
    mvc.perform(get("/api/v1/health-records/" + OWNER).header("Authorization", alice))
        .andExpect(status().isForbidden()).andExpect(header().string("Cache-Control", "no-store"));
    mvc.perform(post("/api/v1/health-records/consent").header("Authorization", alice)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"accepted\":true,\"policyVersion\":\"health-records-v2\"}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.accepted").value(true))
        .andExpect(header().string("Cache-Control", "no-store"));

    String save = saveString(op, 0, profile);
    String first = performSave(alice, save);
    assertThat(first).contains("\"revision\":1").doesNotContain("label", "free text");
    JsonNode firstData = json.readTree(first).at("/data");
    // 未知结果重试：同一 operationId 和同一正文返回同一档案回执，不新增档案。
    // 响应信封的 requestId/serverTime 每次都不同，只比较 data。
    assertThat(json.readTree(performSave(alice, save)).at("/data")).isEqualTo(firstData);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM health_record", Integer.class)).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM health_record_operation", Integer.class)).isEqualTo(1);

    // 不同正文复用 operationId 冲突；不同客户端 revision 也被拒绝。
    String changed = profile.replace("\"CRL\":2.5", "\"CRL\":2.6");
    mvc.perform(post("/api/v1/health-records").header("Authorization", alice)
            .contentType(MediaType.APPLICATION_JSON).content(saveString(op, 0, changed)))
        .andExpect(status().isConflict());
    mvc.perform(post("/api/v1/health-records").header("Authorization", alice)
            .contentType(MediaType.APPLICATION_JSON).content(saveJson(UUID.randomUUID().toString(), 0, profile)))
        .andExpect(status().isConflict());

    // 第二账号无法读取、导出、覆盖或删除第一账号资源。
    mvc.perform(post("/api/v1/health-records/consent").header("Authorization", bob)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"accepted\":true,\"policyVersion\":\"health-records-v2\"}"))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/health-records/" + OWNER).header("Authorization", bob))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/health-records/" + OWNER + "/export").header("Authorization", bob))
        .andExpect(status().isNotFound());
    mvc.perform(delete("/api/v1/health-records/" + OWNER)
            .param("revision", "1").param("operationId", UUID.randomUUID().toString())
            .header("Authorization", bob))
        .andExpect(status().isNotFound());

    String next = saveJson(UUID.randomUUID().toString(), 1, changed);
    JsonNode revision = json.readTree(performSave(alice, next));
    assertThat(revision.at("/data/revision").asLong()).isEqualTo(2);
    mvc.perform(get("/api/v1/health-records").param("offset", "0").param("limit", "21")
            .header("Authorization", alice))
        .andExpect(status().isUnprocessableEntity());
  }

  @Test
  void internalAdminReadRequiresSecretScopesToUserAndDisablesCaching() throws Exception {
    String alice = bearer("alice-code", "alice-installation");
    consent(alice);
    performSave(alice, saveJson(UUID.randomUUID().toString(), 0, profileJson(OWNER)));
    String aliceUuid = jdbc.queryForObject(
        "SELECT public_uuid FROM app_user WHERE subject_hash=?",
        String.class,
        com.chunyu.pregnancy.common.util.DigestUtils.sha256(
            "test-app-id:synthetic-alice-not-a-real-account"));

    mvc.perform(get("/internal/admin/users/" + aliceUuid + "/health-records"))
        .andExpect(status().isForbidden());
    mvc.perform(get("/internal/admin/users/" + aliceUuid + "/health-records")
            .header("X-Admin-Read-Key", "integration-internal-read-only-secret-32-bytes"))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.data.items.length()").value(1))
        .andExpect(jsonPath("$.data.items[0].id").value(OWNER));
    String bob = bearer("bob-code", "bob-installation");
    String bobUuid = jdbc.queryForObject(
        "SELECT public_uuid FROM app_user WHERE subject_hash=?",
        String.class,
        com.chunyu.pregnancy.common.util.DigestUtils.sha256(
            "test-app-id:synthetic-bob-not-a-real-account"));
    mvc.perform(get("/internal/admin/users/" + bobUuid + "/health-records")
            .header("X-Admin-Read-Key", "integration-internal-read-only-secret-32-bytes"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items.length()").value(0));
  }

  @Test
  void importOnlyCreatesDeleteClearsBodyAndOldRequestsCannotRevive() throws Exception {
    String alice = bearer("alice-code", "alice-installation");
    consent(alice);
    String profile = profileJson(OWNER);
    String importOp = UUID.randomUUID().toString();
    String importBody = importJson(importOp, 0, profile);

    mvc.perform(post("/api/v1/health-records/import").header("Authorization", alice)
            .contentType(MediaType.APPLICATION_JSON)
            .content(importJson(UUID.randomUUID().toString(), 0, profile)
                .replace("\"ownershipConfirmed\":true", "\"ownershipConfirmed\":false")))
        .andExpect(status().isUnprocessableEntity());
    String imported = performImport(alice, importBody);
    assertThat(imported).contains("\"revision\":1");
    JsonNode importedData = json.readTree(imported).at("/data");
    assertThat(json.readTree(performImport(alice, importBody)).at("/data"))
        .isEqualTo(importedData);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM health_record", Integer.class)).isEqualTo(1);

    // 较新云记录不会被旧导入覆盖：新 operationId 明确返回冲突且不写操作回执。
    String newer = profile.replace("\"CRL\":2.5", "\"CRL\":2.7");
    assertThat(json.readTree(performSave(alice, saveJson(UUID.randomUUID().toString(), 1, newer)))
        .at("/data/revision").asLong()).isEqualTo(2);
    mvc.perform(post("/api/v1/health-records/import").header("Authorization", alice)
            .contentType(MediaType.APPLICATION_JSON)
            .content(importJson(UUID.randomUUID().toString(), 0, profile)))
        .andExpect(status().isConflict());
    assertThat(json.readTree(performGet(alice, OWNER)).at("/data/profile/records/0/measurements/CRL").asDouble())
        .isEqualTo(2.7);

    String deleteOp = UUID.randomUUID().toString();
    mvc.perform(delete("/api/v1/health-records/" + OWNER)
            .param("revision", "2").param("operationId", deleteOp).header("Authorization", alice))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.deleted").value(true))
        .andExpect(header().string("Cache-Control", "no-store"));
    mvc.perform(delete("/api/v1/health-records/" + OWNER)
            .param("revision", "2").param("operationId", deleteOp).header("Authorization", alice))
        .andExpect(status().isOk());
    assertThat(jdbc.queryForObject("SELECT profile_json FROM health_record WHERE record_id=?", String.class, OWNER))
        .isNull();
    mvc.perform(get("/api/v1/health-records/" + OWNER).header("Authorization", alice))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/health-records").header("Authorization", alice))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(0));
    mvc.perform(post("/api/v1/health-records").header("Authorization", alice)
            .contentType(MediaType.APPLICATION_JSON).content(saveJson(UUID.randomUUID().toString(), 2, newer)))
        .andExpect(status().isConflict());
    mvc.perform(post("/api/v1/health-records/import").header("Authorization", alice)
            .contentType(MediaType.APPLICATION_JSON).content(importJson(UUID.randomUUID().toString(), 0, profile)))
        .andExpect(status().isConflict());
    assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM health_record_operation WHERE action='delete' AND record_id=?",
            Integer.class, OWNER))
        .isEqualTo(1);
    assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM health_record_operation WHERE record_id=? AND result_json IS NOT NULL",
            Integer.class, OWNER))
        .isZero();
  }

  @Test
  void preservedDeletionMarkerMasksAndReplaysAStaleBackupSnapshot() throws Exception {
    String alice = bearer("alice-code", "alice-installation");
    consent(alice);
    String profile = profileJson(OWNER);
    String saveOperation = UUID.randomUUID().toString();
    String saveBody = saveJson(saveOperation, 0, profile);
    JsonNode saved = json.readTree(performSave(alice, saveBody)).at("/data");
    long userId = jdbc.queryForObject(
        "SELECT user_id FROM health_record WHERE record_id=?", Long.class, OWNER);

    mvc.perform(delete("/api/v1/health-records/" + OWNER)
            .param("revision", "1")
            .param("operationId", UUID.randomUUID().toString())
            .header("Authorization", alice))
        .andExpect(status().isOk());
    assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM health_record_tombstone WHERE user_id=? AND record_id=?",
            Integer.class, userId, OWNER))
        .isEqualTo(1);

    // Simulate restoring a stale health_record + idempotency snapshot while preserving
    // the independently retained deletion marker. No real health data or production DB is used.
    jdbc.update(
        "UPDATE health_record SET profile_json=?,deleted_at=NULL,revision=1 WHERE user_id=? AND record_id=?",
        profile, userId, OWNER);
    jdbc.update(
        "UPDATE health_record_operation SET result_json=? WHERE user_id=? AND record_id=? AND action='save'",
        saved.toString(), userId, OWNER);

    mvc.perform(get("/api/v1/health-records/" + OWNER).header("Authorization", alice))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/health-records/" + OWNER + "/export").header("Authorization", alice))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/health-records").header("Authorization", alice))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(0));
    mvc.perform(post("/api/v1/health-records").header("Authorization", alice)
            .contentType(MediaType.APPLICATION_JSON).content(saveBody))
        .andExpect(status().isConflict());
    mvc.perform(post("/api/v1/health-records/import").header("Authorization", alice)
            .contentType(MediaType.APPLICATION_JSON)
            .content(importJson(UUID.randomUUID().toString(), 0, profile)))
        .andExpect(status().isConflict());

    // Replay deletion into the restored tables before opening the restored service.
    jdbc.update(
        "UPDATE health_record SET profile_json=NULL,deleted_at=(SELECT deleted_at FROM health_record_tombstone "
            + "WHERE user_id=? AND record_id=?),updated_at=CURRENT_TIMESTAMP WHERE user_id=? AND record_id=?",
        userId, OWNER, userId, OWNER);
    jdbc.update(
        "UPDATE health_record_operation SET result_json=NULL WHERE user_id=? AND record_id=?",
        userId, OWNER);
    assertThat(jdbc.queryForObject(
            "SELECT profile_json FROM health_record WHERE user_id=? AND record_id=?",
            String.class, userId, OWNER))
        .isNull();
    assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM health_record_operation WHERE user_id=? AND record_id=? AND result_json IS NOT NULL",
            Integer.class, userId, OWNER))
        .isZero();
  }

  private String bearer(String code, String installation) throws Exception {
    String result = mvc.perform(post("/api/v1/auth/wx-login")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"code\":\"" + code + "\",\"installationId\":\"" + installation + "\"}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + json.readTree(result).at("/data/accessToken").asText();
  }

  private void consent(String bearer) throws Exception {
    mvc.perform(post("/api/v1/health-records/consent").header("Authorization", bearer)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"accepted\":true,\"policyVersion\":\"health-records-v2\"}"))
        .andExpect(status().isOk());
  }

  private String performSave(String bearer, String body) throws Exception {
    return mvc.perform(post("/api/v1/health-records").header("Authorization", bearer)
            .contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
        .andReturn().getResponse().getContentAsString();
  }

  private String performImport(String bearer, String body) throws Exception {
    return mvc.perform(post("/api/v1/health-records/import").header("Authorization", bearer)
            .contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
        .andReturn().getResponse().getContentAsString();
  }

  private String performGet(String bearer, String id) throws Exception {
    return mvc.perform(get("/api/v1/health-records/" + id).header("Authorization", bearer))
        .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
        .andReturn().getResponse().getContentAsString();
  }

  private static String saveJson(String operationId, long expected, String profile) {
    return "{\"operationId\":\"" + operationId + "\",\"expectedRevision\":" + expected
        + ",\"profile\":" + profile + "}";
  }

  private static String saveString(String operationId, long expected, String profile) {
    return saveJson(operationId, expected, profile);
  }

  private static String importJson(String operationId, long expected, String profile) {
    return "{\"operationId\":\"" + operationId + "\",\"expectedRevision\":" + expected
        + ",\"ownershipConfirmed\":true,\"profile\":" + profile + "}";
  }

  private static String profileJson(String id) {
    return "{\"id\":\"" + id + "\",\"fetusCount\":1,\"chorionicity\":\"unknown\",\"state\":\"active\","
        + "\"basis\":{\"id\":\"" + id + "\",\"method\":\"LMP\",\"anchorDate\":\"2025-01-01\","
        + "\"lmpEquivalent\":\"2025-01-01\",\"edd\":\"2025-10-08\","
        + "\"referenceIds\":[\"gestation-lmp-v1\"],\"warnings\":[],"
        + "\"input\":{\"method\":\"LMP\",\"date\":\"2025-01-01\"},"
        + "\"createdAt\":\"2025-01-10T00:00:00Z\"},"
        + "\"records\":[{\"id\":\"" + RECORD + "\",\"profileId\":\"" + id + "\","
        + "\"date\":\"2025-03-01\",\"gaDays\":60,\"standard\":\"INTERGROWTH\","
        + "\"measurements\":{\"CRL\":2.5},\"efwGrams\":null,"
        + "\"formulaVersion\":\"MEASUREMENTS_ONLY_V1\",\"referenceVersion\":\"test-v1\","
        + "\"fetus\":\"singleton\"}],"
        + "\"basisHistory\":[],\"recordHistory\":[],"
        + "\"observations\":[{\"id\":\"" + OBSERVATION + "\",\"profileId\":\"" + id + "\","
        + "\"tool\":\"biometry\",\"date\":\"2025-03-01\",\"gaDays\":60,\"fetus\":\"singleton\","
        + "\"raw\":{\"value\":\"2.5\"},\"unit\":\"cm\",\"normalized\":{\"value\":2.5},"
        + "\"status\":\"ready\",\"formulaId\":\"TEST_V1\",\"referenceIds\":[],"
        + "\"createdAt\":\"2025-03-01T00:00:00Z\",\"revision\":1}],"
        + "\"appointments\":[{\"id\":\"" + APPOINTMENT + "\",\"profileId\":\"" + id + "\","
        + "\"kind\":\"antenatal_visit\",\"date\":\"2025-04-01\",\"time\":\"08:30\","
        + "\"status\":\"planned\",\"revision\":1}]}";
  }
}
