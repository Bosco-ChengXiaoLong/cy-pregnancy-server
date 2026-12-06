package com.chunyu.pregnancy.dto.response;

import lombok.Getter;

/** Poll result. Bearer credentials are returned only once in the POST response body. */
@Getter
public class WebLoginStatusResponse {
  private final String status;
  private final TokenResponse tokens;

  public WebLoginStatusResponse(String status, TokenResponse tokens) {
    this.status = status;
    this.tokens = tokens;
  }
}
