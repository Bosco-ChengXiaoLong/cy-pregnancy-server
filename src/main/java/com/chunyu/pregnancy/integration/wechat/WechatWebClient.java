package com.chunyu.pregnancy.integration.wechat;

import com.chunyu.pregnancy.common.exception.BizException;
import com.chunyu.pregnancy.config.WechatWebProperties;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/** Exchanges website OAuth codes only on the server; raw codes and WeChat credentials are never logged. */
@Component
public class WechatWebClient {
  private final WechatWebProperties properties;
  private final RestTemplate http = new RestTemplate();

  public WechatWebClient(WechatWebProperties properties) {
    this.properties = properties;
  }

  @SuppressWarnings("unchecked")
  public WechatIdentity exchange(String code) {
    if (!properties.isConfigured())
      throw new BizException(503, "WECHAT_WEB_NOT_CONFIGURED", "微信网页登录尚未配置");
    try {
      String tokenUrl = UriComponentsBuilder.fromHttpUrl("https://api.weixin.qq.com/sns/oauth2/access_token")
          .queryParam("appid", properties.getAppId())
          .queryParam("secret", properties.getSecret())
          .queryParam("code", code)
          .queryParam("grant_type", "authorization_code")
          .build().encode().toUriString();
      Map<String, Object> token = http.getForObject(tokenUrl, Map.class);
      String openId = text(token, "openid");
      String accessToken = text(token, "access_token");
      if (!StringUtils.hasText(openId) || !StringUtils.hasText(accessToken))
        throw new BizException(401, "WX_CODE_INVALID", "微信登录凭证无效或已过期，请重新发起登录");
      String unionId = text(token, "unionid");
      String userInfoUrl = UriComponentsBuilder.fromHttpUrl("https://api.weixin.qq.com/sns/userinfo")
          .queryParam("access_token", accessToken)
          .queryParam("openid", openId)
          .queryParam("lang", "zh_CN")
          .build().encode().toUriString();
      Map<String, Object> userInfo = http.getForObject(userInfoUrl, Map.class);
      if (!StringUtils.hasText(unionId)) unionId = text(userInfo, "unionid");
      return new WechatIdentity(openId, unionId);
    } catch (BizException ex) {
      throw ex;
    } catch (RestClientException | IllegalArgumentException ex) {
      throw new BizException(503, "WECHAT_UNAVAILABLE", "微信登录暂不可用，请稍后重试");
    }
  }

  private static String text(Map<String, Object> values, String key) {
    Object value = values == null ? null : values.get(key);
    return value instanceof String ? (String) value : null;
  }
}
