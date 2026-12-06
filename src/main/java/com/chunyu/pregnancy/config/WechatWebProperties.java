package com.chunyu.pregnancy.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** H5 微信网站应用配置；网站应用密钥只在服务端读取。 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.wechat.web")
public class WechatWebProperties {
  private String appId;
  private String secret;
  private String callbackUrl;
  private String returnUrl;
  private long transactionSeconds = 300;

  public boolean isConfigured() {
    return StringUtils.hasText(appId)
        && StringUtils.hasText(secret)
        && StringUtils.hasText(callbackUrl)
        && callbackUrl.startsWith("https://")
        && StringUtils.hasText(returnUrl)
        && returnUrl.startsWith("https://");
  }
}
