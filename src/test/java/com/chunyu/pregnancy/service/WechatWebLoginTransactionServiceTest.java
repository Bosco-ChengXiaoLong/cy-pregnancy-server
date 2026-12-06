package com.chunyu.pregnancy.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chunyu.pregnancy.common.exception.BizException;
import com.chunyu.pregnancy.config.WechatWebProperties;
import java.util.Collections;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class WechatWebLoginTransactionServiceTest {
  @Test
  void missingTransactionIsReportedAsExpired() {
    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
    when(redis.opsForHash()).thenReturn(hashes);
    when(hashes.entries(anyString())).thenReturn(Collections.emptyMap());
    WechatWebLoginTransactionService service = new WechatWebLoginTransactionService(redis, configured());

    assertThatThrownBy(() -> service.status(UUID.randomUUID().toString(), "poll-token"))
        .isInstanceOf(BizException.class)
        .satisfies(error -> {
          BizException businessError = (BizException) error;
          org.assertj.core.api.Assertions.assertThat(businessError.getStatus()).isEqualTo(410);
          org.assertj.core.api.Assertions.assertThat(businessError.getCode())
              .isEqualTo("LOGIN_TRANSACTION_EXPIRED");
        });
  }

  @Test
  void redisFailurePreventsCreatingALoginTransaction() {
    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    doThrow(new IllegalStateException("redis unavailable"))
        .when(redis)
        .execute(any(RedisScript.class), anyList(), any(Object[].class));
    WechatWebLoginTransactionService service = new WechatWebLoginTransactionService(redis, configured());

    assertThatThrownBy(service::create)
        .isInstanceOf(BizException.class)
        .satisfies(error -> {
          BizException businessError = (BizException) error;
          org.assertj.core.api.Assertions.assertThat(businessError.getStatus()).isEqualTo(503);
          org.assertj.core.api.Assertions.assertThat(businessError.getCode())
              .isEqualTo("AUTH_SERVICE_UNAVAILABLE");
        });
  }

  private WechatWebProperties configured() {
    WechatWebProperties properties = new WechatWebProperties();
    properties.setAppId("test-app-id");
    properties.setSecret("test-secret");
    properties.setCallbackUrl("https://example.invalid/callback");
    properties.setReturnUrl("https://example.invalid/");
    return properties;
  }
}
