package com.chunyu.pregnancy.dto.response;

import java.time.Instant;

public class WebLoginTransactionResponse {
  public final String transactionId;
  public final String pollToken;
  public final String qrUrl;
  public final String authorizationUrl;
  public final Instant expiresAt;

  public WebLoginTransactionResponse(
      String transactionId, String pollToken, String qrUrl, String authorizationUrl, Instant expiresAt) {
    this.transactionId = transactionId;
    this.pollToken = pollToken;
    this.qrUrl = qrUrl;
    this.authorizationUrl = authorizationUrl;
    this.expiresAt = expiresAt;
  }
}
