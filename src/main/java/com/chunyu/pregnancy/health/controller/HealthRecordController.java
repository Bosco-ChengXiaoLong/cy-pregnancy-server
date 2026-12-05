package com.chunyu.pregnancy.health.controller;

import com.chunyu.pregnancy.common.exception.BizException;
import com.chunyu.pregnancy.common.result.ApiResponse;
import com.chunyu.pregnancy.health.dto.CloudDtos;
import com.chunyu.pregnancy.health.service.HealthRecordService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import javax.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 健康档案请求始终从已认证 JWT 的 subject 确定主体；每个响应都标记 no-store。 */
@RestController
@RequestMapping("/api/v1/health-records")
public class HealthRecordController {
  private final HealthRecordService service;
  private final ObjectMapper json;

  public HealthRecordController(HealthRecordService service, ObjectMapper json) {
    this.service = service;
    this.json = json;
  }

  private static long userId(Jwt jwt) {
    return Long.parseLong(jwt.getSubject());
  }

  private static <T> ResponseEntity<ApiResponse<T>> noStore(ApiResponse<T> body) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
  }

  @GetMapping("/consent")
  public ResponseEntity<ApiResponse<CloudDtos.ConsentResponse>> consent(@AuthenticationPrincipal Jwt jwt) {
    return noStore(ApiResponse.ok(service.consent(userId(jwt))));
  }

  @PostMapping("/consent")
  public ResponseEntity<ApiResponse<CloudDtos.ConsentResponse>> updateConsent(
      @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody CloudDtos.ConsentRequest request) {
    return noStore(ApiResponse.ok(service.updateConsent(userId(jwt), request)));
  }

  @GetMapping
  public ResponseEntity<ApiResponse<CloudDtos.ListResponse>> list(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam(defaultValue = "0") int offset,
      @RequestParam(defaultValue = "20") int limit) {
    return noStore(ApiResponse.ok(service.list(userId(jwt), offset, limit)));
  }

  @GetMapping("/{id}")
  public ResponseEntity<ApiResponse<CloudDtos.HealthRecord>> get(
      @AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    return noStore(ApiResponse.ok(service.get(userId(jwt), id)));
  }

  @GetMapping("/{id}/export")
  public ResponseEntity<ApiResponse<CloudDtos.HealthRecord>> export(
      @AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    return noStore(ApiResponse.ok(service.exportRecord(userId(jwt), id)));
  }

  @PostMapping
  public ResponseEntity<ApiResponse<CloudDtos.HealthRecord>> save(
      @AuthenticationPrincipal Jwt jwt,
      @Valid @RequestBody CloudDtos.SaveRequest request) throws IOException {
    return noStore(ApiResponse.ok(service.save(userId(jwt), request, body(request))));
  }

  @PostMapping("/import")
  public ResponseEntity<ApiResponse<CloudDtos.HealthRecord>> importRecord(
      @AuthenticationPrincipal Jwt jwt,
      @Valid @RequestBody CloudDtos.ImportRequest request) throws IOException {
    return noStore(ApiResponse.ok(service.importRecord(userId(jwt), request, body(request))));
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<ApiResponse<CloudDtos.DeleteResponse>> delete(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable String id,
      @RequestParam long revision,
      @RequestParam String operationId) {
    return noStore(ApiResponse.ok(service.delete(userId(jwt), id, revision, operationId)));
  }

  /** 请求体只在内存短暂存在，不进入日志；大小由服务端独立校验。 */
  private byte[] body(Object request) {
    try {
      return json.writeValueAsBytes(request);
    } catch (IOException ex) {
      throw new BizException(422, "VALIDATION_FAILED", "请求字段缺失或格式无效");
    }
  }
}
