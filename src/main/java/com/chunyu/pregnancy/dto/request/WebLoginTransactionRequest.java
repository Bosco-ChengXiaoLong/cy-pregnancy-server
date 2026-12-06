package com.chunyu.pregnancy.dto.request;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Pattern;
import javax.validation.constraints.Size;

/** Poll/cancel credentials are sent in a JSON body, never in a URL. */
public class WebLoginTransactionRequest {
  @NotBlank
  @Pattern(regexp = "[0-9a-fA-F-]{36}")
  public String transactionId;

  @NotBlank
  @Size(min = 32, max = 128)
  public String pollToken;
}
