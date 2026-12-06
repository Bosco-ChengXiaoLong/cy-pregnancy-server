package com.chunyu.pregnancy.integration.wechat;

/** Verified identity returned by a server-to-server WeChat code exchange. */
public class WechatIdentity {
  private final String openId;
  private final String unionId;

  public WechatIdentity(String openId, String unionId) {
    this.openId = openId;
    this.unionId = unionId;
  }

  public String getOpenId() { return openId; }
  public String getUnionId() { return unionId; }
}
