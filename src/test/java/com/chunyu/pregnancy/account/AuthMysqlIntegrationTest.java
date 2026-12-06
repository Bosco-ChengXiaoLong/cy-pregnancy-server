package com.chunyu.pregnancy.account;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.chunyu.pregnancy.common.exception.BizException;
import com.chunyu.pregnancy.common.ratelimit.LoginRateLimiter;
import com.chunyu.pregnancy.integration.wechat.WechatGateway;
import com.chunyu.pregnancy.security.TokenService;
import com.chunyu.pregnancy.service.AuthService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 真实MySQL/Flyway/Security集成测试。只允许连接独立测试库，绝不清理开发或生产库。 微信边界用测试替身，避免依赖真实code；该替身不会打包到生产jar。
 * 执行前创建cy_pregnancy_auth_test，并设置RUN_MYSQL_IT=true。
 */
@EnabledIfEnvironmentVariable(named = "RUN_MYSQL_IT", matches = "true")
@ActiveProfiles("test")
@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:mysql://localhost:3306/cy_pregnancy_auth_test?serverTimezone=UTC",
      "spring.datasource.username=root",
      "spring.datasource.password=root",
      "app.jwt.secret=integration-test-only-secret-with-at-least-32-bytes",
      "app.wechat.app-id=test-app-id",
      "app.wechat.secret=test-secret",
      "app.wechat.web.app-id=test-web-app-id",
      "app.wechat.web.secret=test-web-secret",
      "app.wechat.web.callback-url=https://example.invalid/api/v1/auth/wechat-web/callback",
      "app.wechat.web.return-url=https://example.invalid/",
      "ADMIN_READ_KEY=integration-internal-read-only-secret-32-bytes"
    })
@AutoConfigureMockMvc
class AuthMysqlIntegrationTest {
  @Test
  void optionalProfileRoundTripIsPrivateVersionedAndClearable() throws Exception {
    String bearer = "Bearer " + data(login()).get("accessToken");
    mvc.perform(get("/api/v1/me").header("Authorization", bearer))
        .andExpect(jsonPath("$.data.nickname").isEmpty())
        .andExpect(jsonPath("$.data.hasAvatar").value(false));
    java.awt.image.BufferedImage image =
        new java.awt.image.BufferedImage(400, 400, java.awt.image.BufferedImage.TYPE_INT_RGB);
    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(image, "png", bytes);
    mvc.perform(
            multipart("/api/v1/me/profile")
                .file(
                    new org.springframework.mock.web.MockMultipartFile(
                        "avatar", "avatar.png", "image/png", bytes.toByteArray()))
                .param("nickname", "春雨用户")
                .param("wxCode", "fresh-code")
                .param("revision", "0")
                .header("Authorization", bearer))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.nickname").value("春雨用户"))
        .andExpect(jsonPath("$.data.hasAvatar").value(true))
        .andExpect(jsonPath("$.data.profileRevision").value(1));
    org.mockito.Mockito.verify(wechat).checkNickname("test-openid-not-a-real-account", "春雨用户");
    mvc.perform(get("/api/v1/me/avatar")).andExpect(status().isUnauthorized());
    byte[] jpeg =
        mvc.perform(get("/api/v1/me/avatar").header("Authorization", bearer))
            .andExpect(status().isOk())
            .andExpect(content().contentType("image/jpeg"))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    assertThat(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(jpeg)).getWidth())
        .isEqualTo(256);
    mvc.perform(
            post("/api/v1/me/profile")
                .contentType("application/json")
                .header("Authorization", bearer)
                .content("{\"nickname\":\"conflict\",\"wxCode\":\"fresh\",\"revision\":0}"))
        .andExpect(status().isConflict());
    mvc.perform(delete("/api/v1/me/profile").param("revision", "1").header("Authorization", bearer))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.hasAvatar").value(false))
        .andExpect(jsonPath("$.data.nickname").isEmpty())
        .andExpect(jsonPath("$.data.profileRevision").value(2));
    mvc.perform(get("/api/v1/me/avatar").header("Authorization", bearer))
        .andExpect(status().isNotFound());
  }

  @Test
  void failedModerationNeverPersistsAndWechatIdentityMustMatch() throws Exception {
    String bearer = "Bearer " + data(login()).get("accessToken");
    org.mockito.Mockito.doThrow(new BizException(503, "MODERATION_UNAVAILABLE", "检查不可用"))
        .when(wechat)
        .checkNickname(anyString(), anyString());
    String body = "{\"nickname\":\"test\",\"wxCode\":\"fresh\",\"revision\":0}";
    mvc.perform(
            post("/api/v1/me/profile")
                .contentType("application/json")
                .header("Authorization", bearer)
                .content(body))
        .andExpect(status().isServiceUnavailable());
    assertThat(jdbc.queryForObject("SELECT profile_revision FROM app_user", Long.class)).isZero();
    when(wechat.exchangeOpenId("other-code")).thenReturn("another-wechat-account");
    mvc.perform(
            post("/api/v1/me/profile")
                .contentType("application/json")
                .header("Authorization", bearer)
                .content(body.replace("fresh", "other-code")))
        .andExpect(status().isForbidden());
    assertThat(jdbc.queryForObject("SELECT nickname FROM app_user", String.class)).isNull();
  }

  @Test
  void avatarPayloadAndNicknameAreValidatedWithoutSaving() throws Exception {
    String bearer = "Bearer " + data(login()).get("accessToken");
    mvc.perform(
            multipart("/api/v1/me/profile")
                .file(
                    new org.springframework.mock.web.MockMultipartFile(
                        "avatar",
                        "fake.jpg",
                        "image/jpeg",
                        "not-image".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .param("nickname", "")
                .param("wxCode", "fresh-code")
                .param("revision", "0")
                .header("Authorization", bearer))
        .andExpect(status().isUnprocessableEntity());
    mvc.perform(
            post("/api/v1/me/profile")
                .contentType("application/json")
                .header("Authorization", bearer)
                .content("{\"nickname\":\"bad\\nname\",\"wxCode\":\"fresh\",\"revision\":0}"))
        .andExpect(status().isUnprocessableEntity());
    assertThat(jdbc.queryForObject("SELECT profile_revision FROM app_user", Long.class)).isZero();
  }

  @Test
  void internalAdminReadIsGatedBoundedAndDoesNotLeakIdentity() throws Exception {
    login();
    mvc.perform(get("/internal/admin/users")).andExpect(status().isForbidden());
    mvc.perform(get("/internal/admin/users").header("X-Admin-Read-Key", "wrong"))
        .andExpect(status().isForbidden());
    String key = "integration-internal-read-only-secret-32-bytes";
    String body =
        mvc.perform(get("/internal/admin/users").header("X-Admin-Read-Key", key))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.records[0].uuid").isString())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(body)
        .doesNotContain("subject_hash", "subjectHash", "refreshToken", "installationId", "appId");
    String uuid = json.readTree(body).at("/data/records/0/uuid").asText();
    mvc.perform(get("/internal/admin/users").header("X-Admin-Read-Key", key).param("q", "中文%_!"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.records.length()").value(0));
    assertThat(UUID.fromString(uuid)).isNotNull();
    mvc.perform(get("/internal/admin/users/" + uuid).header("X-Admin-Read-Key", key))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.activeSessions").value(1));
    mvc.perform(get("/internal/admin/users").header("X-Admin-Read-Key", key).param("limit", "101"))
        .andExpect(status().isUnprocessableEntity());
    mvc.perform(
            get("/internal/admin/user-stats").header("X-Admin-Read-Key", key).param("days", "7"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.total").value(1))
        .andExpect(jsonPath("$.data.trend.length()").value(7));
  }

  @Test
  void webQrTransactionIsBoundToBrowserExpiresAndConsumesStateOnce() throws Exception {
    String body =
        mvc.perform(post("/api/v1/auth/wechat-web/qr"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.transactionId").isString())
            .andExpect(jsonPath("$.data.pollToken").isString())
            .andExpect(jsonPath("$.data.qrUrl").value(org.hamcrest.Matchers.containsString("snsapi_login")))
            .andReturn().getResponse().getContentAsString();
    com.fasterxml.jackson.databind.JsonNode data = json.readTree(body).path("data");
    String transactionId = data.path("transactionId").asText();
    String pollToken = data.path("pollToken").asText();
    String qrUrl = data.path("qrUrl").asText();
    String state = java.net.URLDecoder.decode(
        org.springframework.web.util.UriComponentsBuilder.fromUriString(qrUrl).build().getQueryParams().getFirst("state"),
        java.nio.charset.StandardCharsets.UTF_8.name());
    mvc.perform(post("/api/v1/auth/wechat-web/qr/status").contentType("application/json")
            .content(json.writeValueAsString(new WebLoginTransactionRequestBody(transactionId, pollToken))))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("WAITING"));
    assertThat(webLoginTransactions.claimCallback(state)).isEqualTo(transactionId);
    assertThatThrownBy(() -> webLoginTransactions.claimCallback(state))
        .isInstanceOf(BizException.class).satisfies(ex -> assertThat(((BizException) ex).getStatus()).isEqualTo(401));
    mvc.perform(post("/api/v1/auth/wechat-web/qr/cancel").contentType("application/json")
            .content(json.writeValueAsString(new WebLoginTransactionRequestBody(transactionId, pollToken))))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.cancelled").value(false));

    String cancellable =
        mvc.perform(post("/api/v1/auth/wechat-web/qr")).andReturn().getResponse().getContentAsString();
    com.fasterxml.jackson.databind.JsonNode pending = json.readTree(cancellable).path("data");
    String cancelBody = json.writeValueAsString(
        new WebLoginTransactionRequestBody(pending.path("transactionId").asText(), pending.path("pollToken").asText()));
    mvc.perform(post("/api/v1/auth/wechat-web/qr/cancel").contentType("application/json").content(cancelBody))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.cancelled").value(true));
    mvc.perform(post("/api/v1/auth/wechat-web/qr/status").contentType("application/json").content(cancelBody))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CANCELLED"));
  }

  @Test
  void mobileWebAuthorizationCallbackReturnsTokensOnlyFromOnePoll() throws Exception {
    data(login());
    mvc.perform(post("/api/v1/auth/wechat-web/mobile")
            .contentType("application/json").content("{\"returnPath\":\"//attacker.invalid/\"}"))
        .andExpect(status().isBadRequest());
    String response = mvc.perform(post("/api/v1/auth/wechat-web/mobile")
            .contentType("application/json")
            .content("{\"returnPath\":\"/pages/mine/account?tab=privacy#/records\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.authorizationUrl").value(org.hamcrest.Matchers.containsString("snsapi_userinfo")))
        .andReturn().getResponse().getContentAsString();
    com.fasterxml.jackson.databind.JsonNode tx = json.readTree(response).path("data");
    String state = org.springframework.web.util.UriComponentsBuilder.fromUriString(tx.path("authorizationUrl").asText())
        .build().getQueryParams().getFirst("state");
    mvc.perform(get("/api/v1/auth/wechat-web/callback").param("code", "web-code").param("state", state))
        .andExpect(status().isFound())
        .andExpect(header().string("Location", org.hamcrest.Matchers.containsString(
            "/pages/mine/account?tab=privacy&wechatLogin=complete#/records")));
    String pollBody = json.writeValueAsString(new WebLoginTransactionRequestBody(
        tx.path("transactionId").asText(), tx.path("pollToken").asText()));
    String poll = mvc.perform(post("/api/v1/auth/wechat-web/qr/status")
            .contentType("application/json").content(pollBody))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("READY"))
        .andExpect(jsonPath("$.data.tokens.accessToken").isString())
        .andReturn().getResponse().getContentAsString();
    assertThat(poll).doesNotContain("test-web-openid", "test-shared-union-id");
    mvc.perform(post("/api/v1/auth/wechat-web/qr/status")
            .contentType("application/json").content(pollBody))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("CONSUMED"))
        .andExpect(jsonPath("$.data.tokens").doesNotExist());

    String cancelled = mvc.perform(post("/api/v1/auth/wechat-web/mobile")
            .contentType("application/json")
            .content("{\"returnPath\":\"/?mode=web#/pages/index/index\"}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    com.fasterxml.jackson.databind.JsonNode cancelledTx = json.readTree(cancelled).path("data");
    String cancelledState = org.springframework.web.util.UriComponentsBuilder
        .fromUriString(cancelledTx.path("authorizationUrl").asText())
        .build().getQueryParams().getFirst("state");
    mvc.perform(get("/api/v1/auth/wechat-web/callback")
            .param("error", "access_denied").param("state", cancelledState))
        .andExpect(status().isFound())
        .andExpect(header().string("Location", org.hamcrest.Matchers.containsString(
            "/?mode=web&wechatLogin=cancelled#/pages/index/index")));
  }

  @Test
  void authenticatedUserCanExplicitlyBindAWebIdentityWithoutSharedUnionId() throws Exception {
    String bearer = "Bearer " + data(login()).get("accessToken");
    when(webWechat.exchange("bind-code"))
        .thenReturn(new com.chunyu.pregnancy.integration.wechat.WechatIdentity("verified-web-openid", null));
    String raw = mvc.perform(post("/api/v1/auth/wechat-web/bind")
            .header("Authorization", bearer)
            .contentType("application/json")
            .content("{\"mobile\":false}"))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    com.fasterxml.jackson.databind.JsonNode tx = json.readTree(raw).path("data");
    String state = org.springframework.web.util.UriComponentsBuilder.fromUriString(tx.path("qrUrl").asText())
        .build().getQueryParams().getFirst("state");
    mvc.perform(get("/api/v1/auth/wechat-web/callback").param("code", "bind-code").param("state", state))
        .andExpect(status().isFound())
        .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("wechatLogin=bound")));
    String poll = json.writeValueAsString(new WebLoginTransactionRequestBody(
        tx.path("transactionId").asText(), tx.path("pollToken").asText()));
    mvc.perform(post("/api/v1/auth/wechat-web/qr/status").contentType("application/json").content(poll))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("BOUND"));
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wechat_web_identity", Integer.class)).isEqualTo(1);
  }

  @Test
  void bindingCannotMoveAUnionIdentityBetweenAccountsOrAcceptClientOwnerIds() throws Exception {
    String bearer = "Bearer " + data(login()).get("accessToken");
    jdbc.update("INSERT INTO app_user(app_id,subject_hash,union_id_hash,public_uuid,account_status,cloud_data_epoch,created_at) VALUES(?,?,?,?,?,1,UTC_TIMESTAMP(6))",
        "test-app-id", "another-openid-hash", com.chunyu.pregnancy.common.util.DigestUtils.sha256("union:other-union-id"), UUID.randomUUID().toString(), "active");
    when(webWechat.exchange("conflict-code"))
        .thenReturn(new com.chunyu.pregnancy.integration.wechat.WechatIdentity("conflict-openid", "other-union-id"));
    String txRaw = mvc.perform(post("/api/v1/auth/wechat-web/bind")
            .header("Authorization", bearer).contentType("application/json").content("{\"mobile\":false}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    com.fasterxml.jackson.databind.JsonNode tx = json.readTree(txRaw).path("data");
    String state = org.springframework.web.util.UriComponentsBuilder.fromUriString(tx.path("qrUrl").asText())
        .build().getQueryParams().getFirst("state");
    mvc.perform(get("/api/v1/auth/wechat-web/callback").param("code", "conflict-code").param("state", state))
        .andExpect(status().isFound());
    String poll = json.writeValueAsString(new WebLoginTransactionRequestBody(
        tx.path("transactionId").asText(), tx.path("pollToken").asText()));
    mvc.perform(post("/api/v1/auth/wechat-web/qr/status").contentType("application/json").content(poll))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("FAILED"));
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wechat_web_identity", Integer.class)).isZero();
    mvc.perform(post("/api/v1/auth/wechat-web/bind").header("Authorization", bearer)
            .contentType("application/json").content("{\"mobile\":false,\"userId\":999}"))
        .andExpect(status().isBadRequest());
  }

  private static class WebLoginTransactionRequestBody {
    public final String transactionId;
    public final String pollToken;
    WebLoginTransactionRequestBody(String transactionId, String pollToken) {
      this.transactionId = transactionId;
      this.pollToken = pollToken;
    }
  }

  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper json;
  @Autowired AuthService auth;
  @Autowired com.chunyu.pregnancy.service.WechatWebLoginTransactionService webLoginTransactions;
  @Autowired TokenService tokens;
  @Autowired LoginRateLimiter limiter;
  @MockBean WechatGateway wechat;
  @MockBean com.chunyu.pregnancy.integration.wechat.WechatWebClient webWechat;

  @BeforeEach
  void resetOwnedTestDatabase() {
    assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class))
        .isEqualTo("cy_pregnancy_auth_test");
    jdbc.update("DELETE FROM refresh_token_history");
    jdbc.update("DELETE FROM auth_session");
    jdbc.update("DELETE FROM wechat_web_identity");
    jdbc.update("DELETE FROM app_user");
    when(wechat.exchangeOpenId(anyString())).thenReturn("test-openid-not-a-real-account");
    when(wechat.exchangeMiniIdentity(anyString()))
        .thenReturn(new com.chunyu.pregnancy.integration.wechat.WechatIdentity(
            "test-openid-not-a-real-account", "test-shared-union-id"));
    when(webWechat.exchange(anyString()))
        .thenReturn(new com.chunyu.pregnancy.integration.wechat.WechatIdentity(
            "test-web-openid", "test-shared-union-id"));
  }

  private Map<String, Object> login() throws Exception {
    String response =
        mvc.perform(
                post("/api/v1/auth/wx-login")
                    .contentType("application/json")
                    .content(
                        "{\"code\":\"test-code\",\"installationId\":\"test-installation-001\"}"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return json.readValue(
        response, json.getTypeFactory().constructMapType(Map.class, String.class, Object.class));
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> data(Map<String, Object> response) {
    return (Map<String, Object>) response.get("data");
  }

  private String refreshBody(String refresh) throws Exception {
    return json.writeValueAsString(java.util.Collections.singletonMap("refreshToken", refresh));
  }

  @Test
  void anonymousAccessIsRejectedAndCapabilitiesDoNotPretendSyncWorks() throws Exception {
    mvc.perform(get("/api/v1/me"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.requestId").isNotEmpty());
    mvc.perform(get("/api/v1/capabilities"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.sync").value(false));
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user", Integer.class)).isZero();
  }

  @Test
  void repeatedWechatIdentityCreatesOneUserAndNoSensitiveResponseFields() throws Exception {
    Map<String, Object> first = data(login());
    login();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user", Integer.class)).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_session", Integer.class))
        .isEqualTo(2);
    assertThat(first).doesNotContainKeys("openid", "session_key", "subjectHash");
    assertThat(jdbc.queryForList("SELECT refresh_token_hash FROM auth_session", String.class))
        .doesNotContain((String) first.get("refreshToken"));
    mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + first.get("accessToken")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.cloudSyncEnabled").value(false));
  }

  @Test
  void logoutImmediatelyInvalidatesAccessAndRefresh() throws Exception {
    Map<String, Object> current = data(login());
    String bearer = "Bearer " + current.get("accessToken");
    mvc.perform(post("/api/v1/auth/logout").header("Authorization", bearer))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/me").header("Authorization", bearer))
        .andExpect(status().isUnauthorized());
    mvc.perform(
            post("/api/v1/auth/refresh")
                .contentType("application/json")
                .content(refreshBody((String) current.get("refreshToken"))))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void refreshRotatesAndOldRefreshReplayRevokesNewAccess() throws Exception {
    Map<String, Object> original = data(login());
    String result =
        mvc.perform(
                post("/api/v1/auth/refresh")
                    .contentType("application/json")
                    .content(refreshBody((String) original.get("refreshToken"))))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    Map<String, Object> rotated = data(json.readValue(result, Map.class));
    assertThat(rotated.get("refreshToken")).isNotEqualTo(original.get("refreshToken"));
    mvc.perform(
            post("/api/v1/auth/refresh")
                .contentType("application/json")
                .content(refreshBody((String) original.get("refreshToken"))))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + rotated.get("accessToken")))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void sessionMustBelongToJwtUserEvenWithValidSignature() throws Exception {
    data(login());
    Long owner = jdbc.queryForObject("SELECT user_id FROM auth_session LIMIT 1", Long.class);
    String session =
        jdbc.queryForObject("SELECT client_uuid FROM auth_session LIMIT 1", String.class);
    String forged = tokens.accessToken(owner + 100L, session);
    mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + forged))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void expiredDatabaseSessionInvalidatesUnexpiredJwt() throws Exception {
    Map<String, Object> current = data(login());
    jdbc.update("UPDATE auth_session SET expires_at=DATE_SUB(UTC_TIMESTAMP(),INTERVAL 1 DAY)");
    mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + current.get("accessToken")))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void blockedAccountCannotContinueUsingSession() throws Exception {
    Map<String, Object> current = data(login());
    jdbc.update("UPDATE app_user SET account_status='closed'");
    mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + current.get("accessToken")))
        .andExpect(status().isUnauthorized());
    mvc.perform(
            post("/api/v1/auth/refresh")
                .contentType("application/json")
                .content(refreshBody((String) current.get("refreshToken"))))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void invalidWechatCodeDoesNotCreateUser() throws Exception {
    when(wechat.exchangeMiniIdentity("bad"))
        .thenThrow(new BizException(401, "WX_CODE_INVALID", "登录凭证无效"));
    mvc.perform(
            post("/api/v1/auth/wx-login")
                .contentType("application/json")
                .content("{\"code\":\"bad\",\"installationId\":\"test-installation-001\"}"))
        .andExpect(status().isUnauthorized());
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user", Integer.class)).isZero();
  }

  @Test
  void clientCannotSupplyOpenidOrOtherUnexpectedFields() throws Exception {
    mvc.perform(
            post("/api/v1/auth/wx-login")
                .contentType("application/json")
                .content(
                    "{\"code\":\"code\",\"installationId\":\"test-installation-001\",\"openid\":\"forged\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void redisLimiterCountsAtomicallyAndRejectsThirtyFirstRequest() {
    String testAddress = "integration-" + UUID.randomUUID();
    for (int i = 0; i < 30; i++) {
      limiter.check("test", testAddress);
    }
    assertThatThrownBy(() -> limiter.check("test", testAddress))
        .isInstanceOf(BizException.class)
        .satisfies(ex -> assertThat(((BizException) ex).getStatus()).isEqualTo(429));
  }

  @Test
  void concurrentRefreshAllowsOnlyOneRotationAndDetectsReplay() throws Exception {
    Map<String, Object> current = data(login());
    String refresh = (String) current.get("refreshToken");
    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    Callable<Boolean> attempt =
        () -> {
          start.await();
          try {
            auth.refresh(refresh);
            return true;
          } catch (BizException ex) {
            assertThat(ex.getStatus()).isEqualTo(401);
            return false;
          }
        };
    try {
      Future<Boolean> first = pool.submit(attempt);
      Future<Boolean> second = pool.submit(attempt);
      start.countDown();
      assertThat(first.get(10, TimeUnit.SECONDS) ^ second.get(10, TimeUnit.SECONDS)).isTrue();
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM auth_session WHERE revoked_at IS NULL", Integer.class))
          .isZero();
    } finally {
      pool.shutdownNow();
    }
  }
}
