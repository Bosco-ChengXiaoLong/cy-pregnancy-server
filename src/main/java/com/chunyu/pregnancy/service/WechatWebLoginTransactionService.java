package com.chunyu.pregnancy.service;

import com.chunyu.pregnancy.common.exception.BizException;
import com.chunyu.pregnancy.common.util.DigestUtils;
import com.chunyu.pregnancy.config.WechatWebProperties;
import com.chunyu.pregnancy.dto.response.WebLoginTransactionResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

/** Redis 中的短时扫码事务只负责状态与一次性 state；不保存微信凭证或健康数据。 */
@Service
public class WechatWebLoginTransactionService {
  private static final String TX_PREFIX = "cy:auth:web:login:tx:";
  private static final String STATE_PREFIX = "cy:auth:web:login:state:";
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final DefaultRedisScript<Long> CREATE =
      new DefaultRedisScript<>(
          "redis.call('HSET',KEYS[1],'stateHash',ARGV[1],'pollHash',ARGV[2],'status','WAITING','purpose',ARGV[5]);"
              + "if ARGV[6]~='' then redis.call('HSET',KEYS[1],'ownerUserId',ARGV[6]) end;"
              + "if ARGV[7]~='' then redis.call('HSET',KEYS[1],'returnPath',ARGV[7]) end;"
              + "redis.call('EXPIRE',KEYS[1],ARGV[3]);redis.call('SET',KEYS[2],ARGV[4],'EX',ARGV[3]);return 1",
          Long.class);
  private static final DefaultRedisScript<Long> CLAIM =
      new DefaultRedisScript<>(
          "if redis.call('GET',KEYS[1])~=ARGV[1] then return 0 end;"
              + "if redis.call('HGET',KEYS[2],'stateHash')~=ARGV[2] then return 0 end;"
              + "if redis.call('HGET',KEYS[2],'status')~='WAITING' then return 0 end;"
              + "redis.call('DEL',KEYS[1]);redis.call('HSET',KEYS[2],'status','PROCESSING');return 1",
          Long.class);
  private static final DefaultRedisScript<Long> CANCEL =
      new DefaultRedisScript<>(
          "if redis.call('HGET',KEYS[1],'pollHash')~=ARGV[1] then return 0 end;"
              + "if redis.call('HGET',KEYS[1],'status')~='WAITING' then return 0 end;"
              + "local s=redis.call('HGET',KEYS[1],'stateHash');redis.call('HSET',KEYS[1],'status','CANCELLED');"
              + "if s then redis.call('DEL',ARGV[2]..s) end;return 1",
          Long.class);

  private final StringRedisTemplate redis;
  private final WechatWebProperties properties;

  public WechatWebLoginTransactionService(
      StringRedisTemplate redis, WechatWebProperties properties) {
    this.redis = redis;
    this.properties = properties;
  }

  public WebLoginTransactionResponse create() {
    return create(false, null);
  }

  public WebLoginTransactionResponse createMobile(String returnPath) {
    return create(true, null, returnPath);
  }

  public WebLoginTransactionResponse createBinding(
      boolean mobile, Long ownerUserId, String returnPath) {
    return create(mobile, ownerUserId, mobile ? returnPath : null);
  }

  private WebLoginTransactionResponse create(boolean mobile, Long ownerUserId) {
    return create(mobile, ownerUserId, null);
  }

  private WebLoginTransactionResponse create(
      boolean mobile, Long ownerUserId, String returnPath) {
    requireConfigured();
    returnPath = mobile ? safeReturnPath(returnPath) : null;
    if (properties.getTransactionSeconds() < 60 || properties.getTransactionSeconds() > 600)
      throw new BizException(503, "WECHAT_WEB_NOT_CONFIGURED", "微信扫码登录暂不可用");
    String transactionId = UUID.randomUUID().toString();
    String state = randomToken(32);
    String pollToken = randomToken(48);
    String stateHash = DigestUtils.sha256(state);
    String pollHash = DigestUtils.sha256(pollToken);
    String txKey = TX_PREFIX + transactionId;
    try {
      Long created =
          redis.execute(
              CREATE,
              java.util.Arrays.asList(txKey, STATE_PREFIX + stateHash),
              stateHash,
              pollHash,
              Long.toString(properties.getTransactionSeconds()),
              transactionId,
              ownerUserId == null ? "LOGIN" : "BIND",
              ownerUserId == null ? "" : ownerUserId.toString(),
              returnPath == null ? "" : returnPath);
      if (created == null || created != 1L) throw new IllegalStateException("transaction not created");
    } catch (RuntimeException ex) {
      throw new BizException(503, "AUTH_SERVICE_UNAVAILABLE", "登录服务暂不可用，请稍后重试");
    }
    String qrUrl = null;
    String authorizationUrl = null;
    if (mobile) {
      authorizationUrl =
          UriComponentsBuilder.fromHttpUrl("https://open.weixin.qq.com/connect/oauth2/authorize")
              .queryParam("appid", properties.getAppId())
              .queryParam("redirect_uri", properties.getCallbackUrl())
              .queryParam("response_type", "code")
              .queryParam("scope", "snsapi_userinfo")
              .queryParam("state", state)
              .fragment("wechat_redirect")
              .build().encode().toUriString();
    } else {
      qrUrl =
          UriComponentsBuilder.fromHttpUrl("https://open.weixin.qq.com/connect/qrconnect")
              .queryParam("appid", properties.getAppId())
              .queryParam("redirect_uri", properties.getCallbackUrl())
              .queryParam("response_type", "code")
              .queryParam("scope", "snsapi_login")
              .queryParam("state", state)
              .fragment("wechat_redirect")
              .build().encode().toUriString();
    }
    return new WebLoginTransactionResponse(
        transactionId, pollToken, qrUrl, authorizationUrl,
        Instant.now().plusSeconds(properties.getTransactionSeconds()));
  }

  public String status(String transactionId, String pollToken) {
    String key = transactionKey(transactionId);
    try {
      Map<Object, Object> values = redis.opsForHash().entries(key);
      if (values == null || values.isEmpty())
        throw new BizException(410, "LOGIN_TRANSACTION_EXPIRED", "二维码已过期，请重新获取");
      String expected = (String) values.get("pollHash");
      if (!same(expected, DigestUtils.sha256(pollToken)))
        throw new BizException(404, "LOGIN_TRANSACTION_NOT_FOUND", "登录请求不存在或已失效");
      String status = (String) values.get("status");
      return StringUtils.hasText(status) ? status : "EXPIRED";
    } catch (BizException ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new BizException(503, "AUTH_SERVICE_UNAVAILABLE", "登录服务暂不可用，请稍后重试");
    }
  }

  public void completeCallback(String transactionId, Long userId) {
    try {
      String key = transactionKey(transactionId);
      if (!"PROCESSING".equals(redis.opsForHash().get(key, "status")))
        throw new BizException(409, "LOGIN_TRANSACTION_INVALID", "登录请求已失效，请重新发起");
      redis.opsForHash().put(key, "userId", Long.toString(userId));
      redis.opsForHash().put(key, "status", "READY");
    } catch (BizException ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new BizException(503, "AUTH_SERVICE_UNAVAILABLE", "登录服务暂不可用，请稍后重试");
    }
  }

  public Long bindingOwner(String transactionId) {
    try {
      Object value = redis.opsForHash().get(transactionKey(transactionId), "ownerUserId");
      return value == null ? null : Long.valueOf(value.toString());
    } catch (RuntimeException ex) {
      throw new BizException(503, "AUTH_SERVICE_UNAVAILABLE", "登录服务暂不可用，请稍后重试");
    }
  }

  public void completeBinding(String transactionId) {
    try {
      String key = transactionKey(transactionId);
      if (!"PROCESSING".equals(redis.opsForHash().get(key, "status")))
        throw new BizException(409, "LOGIN_TRANSACTION_INVALID", "绑定请求已失效，请重新发起");
      redis.opsForHash().put(key, "status", "BOUND");
    } catch (BizException ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new BizException(503, "AUTH_SERVICE_UNAVAILABLE", "登录服务暂不可用，请稍后重试");
    }
  }

  public boolean consumeBound(String transactionId, String pollToken) {
    DefaultRedisScript<Long> consume = new DefaultRedisScript<>(
        "if redis.call('HGET',KEYS[1],'pollHash')~=ARGV[1] then return 0 end;"
            + "if redis.call('HGET',KEYS[1],'status')~='BOUND' then return 0 end;"
            + "redis.call('HSET',KEYS[1],'status','CONSUMED');return 1",
        Long.class);
    try {
      Long result = redis.execute(consume, Collections.singletonList(transactionKey(transactionId)),
          DigestUtils.sha256(pollToken));
      return result != null && result == 1L;
    } catch (RuntimeException ex) {
      throw new BizException(503, "AUTH_SERVICE_UNAVAILABLE", "登录服务暂不可用，请稍后重试");
    }
  }

  public void failCallback(String transactionId) {
    try {
      String key = transactionKey(transactionId);
      if ("PROCESSING".equals(redis.opsForHash().get(key, "status")))
        redis.opsForHash().put(key, "status", "FAILED");
    } catch (RuntimeException ex) {
      throw new BizException(503, "AUTH_SERVICE_UNAVAILABLE", "登录服务暂不可用，请稍后重试");
    }
  }

  /** One poll atomically consumes a successful callback before issuing its database session. */
  public Long claimReadyUser(String transactionId, String pollToken) {
    DefaultRedisScript<String> claimReady = new DefaultRedisScript<>(
        "if redis.call('HGET',KEYS[1],'pollHash')~=ARGV[1] then return '' end;"
            + "if redis.call('HGET',KEYS[1],'status')~='READY' then return '' end;"
            + "local u=redis.call('HGET',KEYS[1],'userId');"
            + "redis.call('HSET',KEYS[1],'status','CONSUMED');redis.call('HDEL',KEYS[1],'userId');return u or ''",
        String.class);
    try {
      String userId = redis.execute(claimReady, Collections.singletonList(transactionKey(transactionId)),
          DigestUtils.sha256(pollToken));
      return StringUtils.hasText(userId) ? Long.valueOf(userId) : null;
    } catch (RuntimeException ex) {
      throw new BizException(503, "AUTH_SERVICE_UNAVAILABLE", "登录服务暂不可用，请稍后重试");
    }
  }

  public String returnUrl(String transactionId, String result) {
    String baseUrl = properties.getReturnUrl();
    String returnPath = null;
    if (StringUtils.hasText(transactionId)) {
      try {
        Object stored = redis.opsForHash().get(transactionKey(transactionId), "returnPath");
        returnPath = stored == null ? null : stored.toString();
      } catch (RuntimeException ignored) {
        // A callback failure must still land on the configured H5 entry point.
      }
    }
    if (!StringUtils.hasText(returnPath)) {
      String separator = baseUrl.contains("?") ? "&" : "?";
      return baseUrl + separator + "wechatLogin=" + result;
    }
    java.net.URI target = java.net.URI.create(returnPath);
    return UriComponentsBuilder.fromUriString(baseUrl)
        .replacePath(target.getRawPath())
        .replaceQuery(target.getRawQuery())
        .queryParam("wechatLogin", result)
        .fragment(target.getRawFragment())
        .build(true)
        .toUriString();
  }

  /** 微信回调只能以一次性 state 将一个等待中的事务原子推进到处理中。 */
  public String claimCallback(String state) {
    if (!StringUtils.hasText(state) || state.length() > 256)
      throw new BizException(400, "LOGIN_STATE_INVALID", "登录请求无效，请重新扫码");
    String stateHash = DigestUtils.sha256(state);
    String stateKey = STATE_PREFIX + stateHash;
    try {
      String transactionId = redis.opsForValue().get(stateKey);
      if (!StringUtils.hasText(transactionId))
        throw new BizException(401, "LOGIN_STATE_INVALID", "登录请求已过期或已使用，请重新扫码");
      Long claimed =
          redis.execute(
              CLAIM,
              java.util.Arrays.asList(stateKey, transactionKey(transactionId)),
              transactionId,
              stateHash);
      if (claimed == null || claimed != 1L)
        throw new BizException(401, "LOGIN_STATE_INVALID", "登录请求已过期或已使用，请重新扫码");
      return transactionId;
    } catch (BizException ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new BizException(503, "AUTH_SERVICE_UNAVAILABLE", "登录服务暂不可用，请稍后重试");
    }
  }

  public boolean cancel(String transactionId, String pollToken) {
    String key = transactionKey(transactionId);
    String tokenHash = DigestUtils.sha256(pollToken);
    try {
      Long cancelled =
          redis.execute(
              CANCEL,
              Collections.singletonList(key),
              tokenHash,
              STATE_PREFIX);
      return cancelled != null && cancelled == 1L;
    } catch (RuntimeException ex) {
      throw new BizException(503, "AUTH_SERVICE_UNAVAILABLE", "登录服务暂不可用，请稍后重试");
    }
  }

  private String safeReturnPath(String value) {
    if (!StringUtils.hasText(value)) return null;
    if (value.length() > 2048 || !value.startsWith("/") || value.startsWith("//")
        || value.indexOf('\\') >= 0 || value.chars().anyMatch(Character::isISOControl))
      throw new BizException(400, "LOGIN_RETURN_PATH_INVALID", "登录返回位置无效");
    try {
      java.net.URI uri = java.net.URI.create(value);
      if (uri.isAbsolute() || uri.getRawAuthority() != null
          || !StringUtils.hasText(uri.getRawPath()) || !uri.getRawPath().startsWith("/"))
        throw new IllegalArgumentException("not an application-relative path");
      return value;
    } catch (IllegalArgumentException ex) {
      throw new BizException(400, "LOGIN_RETURN_PATH_INVALID", "登录返回位置无效");
    }
  }

  private String transactionKey(String id) {
    try {
      return TX_PREFIX + UUID.fromString(id);
    } catch (RuntimeException ex) {
      throw new BizException(404, "LOGIN_TRANSACTION_NOT_FOUND", "登录请求不存在或已失效");
    }
  }

  private void requireConfigured() {
    if (!properties.isConfigured())
      throw new BizException(503, "WECHAT_WEB_NOT_CONFIGURED", "微信网页登录尚未配置");
  }

  private static String randomToken(int bytes) {
    byte[] value = new byte[bytes];
    RANDOM.nextBytes(value);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
  }

  private static boolean same(String left, String right) {
    return left != null
        && MessageDigest.isEqual(
            left.getBytes(StandardCharsets.US_ASCII), right.getBytes(StandardCharsets.US_ASCII));
  }
}
