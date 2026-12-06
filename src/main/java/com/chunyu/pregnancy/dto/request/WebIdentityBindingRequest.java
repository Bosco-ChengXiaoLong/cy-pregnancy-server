package com.chunyu.pregnancy.dto.request;

/** Chooses the browser presentation only; owner identity always comes from the authenticated JWT. */
public class WebIdentityBindingRequest {
  public boolean mobile;
  public String returnPath;
}
