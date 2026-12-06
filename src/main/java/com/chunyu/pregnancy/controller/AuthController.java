package com.chunyu.pregnancy.controller;

import com.chunyu.pregnancy.service.AuthService;
import com.chunyu.pregnancy.common.ratelimit.LoginRateLimiter;

import javax.servlet.http.HttpServletRequest;
import javax.validation.Valid;
import com.chunyu.pregnancy.dto.request.*;
import com.chunyu.pregnancy.dto.response.*;
import com.chunyu.pregnancy.common.result.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/** 控制器只做参数接收和响应包装；身份校验在过滤器，业务事务在AuthService。 */
// HTTP 控制器：接收请求，返回值由框架序列化为响应，通常是 JSON。
@RestController
// 声明接口路径；类上的公共前缀会与方法上的路径拼接。
@RequestMapping("/api/v1")
// OpenAPI 文档分组说明，仅影响接口文档展示，不负责真实鉴权。
@Tag(name = "小程序账号", description = "微信登录不代表同意云同步")
public class AuthController {
    private final AuthService auth;
    private final LoginRateLimiter rateLimiter;
    private final com.chunyu.pregnancy.service.WechatWebLoginTransactionService webLoginTransactions;
    // 单一构造器由 Spring 自动注入依赖；final 字段表明这些依赖在构造后不再替换。
    public AuthController(
        AuthService auth,
        LoginRateLimiter rateLimiter,
        com.chunyu.pregnancy.service.WechatWebLoginTransactionService webLoginTransactions) {
        this.auth = auth;
        this.rateLimiter = rateLimiter;
        this.webLoginTransactions = webLoginTransactions;
    }

    @PostMapping("/auth/wechat-web/qr")
    @Operation(summary = "创建短时微信扫码登录事务")
    public ApiResponse<WebLoginTransactionResponse> createWebLogin(
        HttpServletRequest request) {
        rateLimiter.check("web-qr-create", request.getRemoteAddr());
        return ApiResponse.ok(webLoginTransactions.create());
    }

    @PostMapping("/auth/wechat-web/mobile")
    @Operation(summary = "创建微信内网页授权登录事务")
    public ApiResponse<WebLoginTransactionResponse> createMobileWebLogin(
        @RequestBody(required = false) WebLoginRequest body,
        HttpServletRequest request) {
        rateLimiter.check("web-mobile-create", request.getRemoteAddr());
        return ApiResponse.ok(webLoginTransactions.createMobile(
            body == null ? null : body.returnPath));
    }

    @PostMapping("/auth/wechat-web/bind")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "为当前已登录账号创建经微信验证的身份绑定事务")
    public ApiResponse<WebLoginTransactionResponse> bindWebIdentity(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody WebIdentityBindingRequest body,
        HttpServletRequest request) {
        rateLimiter.check("web-bind-create", request.getRemoteAddr());
        return ApiResponse.ok(webLoginTransactions.createBinding(
            body.mobile, Long.valueOf(jwt.getSubject()), body.returnPath));
    }

    @GetMapping("/auth/wechat-web/callback")
    @Operation(summary = "处理微信网站应用 OAuth 回调；不在 URL 返回业务令牌")
    public void webLoginCallback(
        @RequestParam(required = false) String code,
        @RequestParam(required = false) String state,
        @RequestParam(required = false) String error,
        HttpServletRequest request,
        javax.servlet.http.HttpServletResponse response) throws java.io.IOException {
        rateLimiter.check("web-callback", request.getRemoteAddr());
        String result = "failed";
        String transactionId = null;
        try {
            transactionId = webLoginTransactions.claimCallback(state);
            if (!org.springframework.util.StringUtils.hasText(code) ||
                org.springframework.util.StringUtils.hasText(error)) {
                webLoginTransactions.failCallback(transactionId);
                result = "cancelled";
            } else {
                Long ownerUserId = webLoginTransactions.bindingOwner(transactionId);
                if (ownerUserId != null) {
                    auth.bindWebIdentity(ownerUserId, code);
                    webLoginTransactions.completeBinding(transactionId);
                    result = "bound";
                } else {
                    Long userId = auth.resolveWebIdentity(code);
                    webLoginTransactions.completeCallback(transactionId, userId);
                    result = "complete";
                }
            }
        } catch (com.chunyu.pregnancy.common.exception.BizException ex) {
            if (transactionId != null) webLoginTransactions.failCallback(transactionId);
        }
        response.sendRedirect(webLoginTransactions.returnUrl(transactionId, result));
    }

    @PostMapping("/auth/wechat-web/qr/status")
    @Operation(summary = "读取扫码事务状态；凭据通过请求体提交")
    public ApiResponse<WebLoginStatusResponse> webLoginStatus(
        @Valid @RequestBody WebLoginTransactionRequest body, HttpServletRequest request) {
        rateLimiter.check("web-qr-poll", request.getRemoteAddr());
        String status = webLoginTransactions.status(body.transactionId, body.pollToken);
        TokenResponse issued = null;
        if ("READY".equals(status)) {
            Long userId = webLoginTransactions.claimReadyUser(body.transactionId, body.pollToken);
            if (userId != null) {
                issued = auth.issueWebSession(userId);
            } else {
                status = webLoginTransactions.status(body.transactionId, body.pollToken);
            }
        } else if ("BOUND".equals(status)) {
            if (!webLoginTransactions.consumeBound(body.transactionId, body.pollToken))
                status = webLoginTransactions.status(body.transactionId, body.pollToken);
        }
        return ApiResponse.ok(new WebLoginStatusResponse(status, issued));
    }

    @PostMapping("/auth/wechat-web/qr/cancel")
    @Operation(summary = "取消当前浏览器创建的扫码事务")
    public ApiResponse<Map<String, Boolean>> cancelWebLogin(
        @Valid @RequestBody WebLoginTransactionRequest body, HttpServletRequest request) {
        rateLimiter.check("web-qr-cancel", request.getRemoteAddr());
        return ApiResponse.ok(
            java.util.Collections.singletonMap(
                "cancelled", webLoginTransactions.cancel(body.transactionId, body.pollToken)));
    }

    // 将下面的方法映射为 POST 接口；请求体解析和业务处理由参数及方法体决定。
    // 参数中的 RequestBody 将 JSON 转成登录 DTO，Valid 再执行字段约束；通过后才进入方法体。
    @PostMapping("/auth/wx-login")
    // OpenAPI 接口说明，仅描述用途；参数校验和鉴权仍由其他注解及代码执行。
    @Operation(summary = "使用微信一次性code登录，不接收客户端openid")
    public ApiResponse<TokenResponse> login(@Valid @RequestBody LoginRequest body, HttpServletRequest request) {
        rateLimiter.check("login", request.getRemoteAddr());
        return ApiResponse.ok(auth.login(body));
    }

    @PostMapping("/auth/refresh")
    @Operation(summary = "轮换续期凭据；客户端必须串行刷新，不能重放旧refreshToken")
    public ApiResponse<TokenResponse> refresh(@Valid @RequestBody RefreshRequest body, HttpServletRequest request) {
        rateLimiter.check("refresh", request.getRemoteAddr());
        return ApiResponse.ok(auth.refresh(body.refreshToken));
    }

    @PostMapping("/auth/logout")
    // 声明 OpenAPI 文档中的认证要求，不会代替 Spring Security 的实际拦截。
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "撤销当前会话，立即阻断尚未到期的JWT")
    public ApiResponse<Void> logout(@AuthenticationPrincipal Jwt jwt) {
        auth.logout(Long.valueOf(jwt.getSubject()), jwt.getClaimAsString("sid"));
        return ApiResponse.ok(null);
    }

    // 将下面的方法映射为 GET 查询接口，不在此声明中处理数据库事务。
    @GetMapping("/me")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "读取当前账户最小信息")
    public ApiResponse<MeResponse> me(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.ok(auth.me(Long.valueOf(jwt.getSubject())));
    }
}
