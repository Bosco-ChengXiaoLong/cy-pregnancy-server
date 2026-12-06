package com.chunyu.pregnancy.service.impl;

import com.chunyu.pregnancy.common.exception.BizException;
import com.chunyu.pregnancy.common.util.DigestUtils;
import com.chunyu.pregnancy.config.AuthProperties;
import com.chunyu.pregnancy.config.WechatProperties;
import com.chunyu.pregnancy.config.WechatWebProperties;
import com.chunyu.pregnancy.dto.request.*;
import com.chunyu.pregnancy.dto.response.*;
import com.chunyu.pregnancy.entity.*;
import com.chunyu.pregnancy.integration.wechat.WechatGateway;
import com.chunyu.pregnancy.integration.wechat.WechatIdentity;
import com.chunyu.pregnancy.integration.wechat.WechatWebClient;
import com.chunyu.pregnancy.mapper.*;
import com.chunyu.pregnancy.security.TokenService;
import com.chunyu.pregnancy.service.AuthService;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.transaction.support.TransactionTemplate;

/** 登录应用服务：控制业务顺序和事务边界。 微信网络调用放在事务外，避免等待微信时长时间占用数据库锁。 token只在事务提交成功后返回；本服务完全不读取或上传孕期健康记录。 */
// 业务层组件：由 Spring 管理，负责组织业务步骤；事务边界仍需由事务代码明确控制。
@Service
public class AuthServiceImpl implements AuthService {
  private final AppUserMapper users;
  private final AuthSessionMapper sessions;
  private final WechatGateway wechat;
  private final WechatWebClient webWechat;
  private final WechatProperties wechatProperties;
  private final WechatWebProperties webProperties;
  private final TokenService tokens;
  private final AuthProperties authProperties;
  private final TransactionTemplate transactions;

  // 单一构造器由 Spring 自动注入依赖；final 字段表明这些依赖在构造后不再替换。
  public AuthServiceImpl(
      AppUserMapper users,
      AuthSessionMapper sessions,
      WechatGateway wechat,
      WechatWebClient webWechat,
      WechatProperties wechatProperties,
      WechatWebProperties webProperties,
      TokenService tokens,
      AuthProperties authProperties,
      TransactionTemplate transactions) {
    this.users = users;
    this.sessions = sessions;
    this.wechat = wechat;
    this.webWechat = webWechat;
    this.wechatProperties = wechatProperties;
    this.webProperties = webProperties;
    this.tokens = tokens;
    this.authProperties = authProperties;
    this.transactions = transactions;
  }

  @Override
  public TokenResponse login(LoginRequest request) {
    WechatIdentity identity = wechat.exchangeMiniIdentity(request.code);
    String openHash = openIdHash(wechatProperties.getAppId(), identity.getOpenId());
    String unionHash = unionIdHash(identity.getUnionId());
    return transactions.execute(status -> {
      AppUser direct = users.findIdentity(wechatProperties.getAppId(), openHash);
      AppUser user = unionHash == null ? null : users.findByUnionIdHash(unionHash);
      if (direct != null && user != null && !direct.getId().equals(user.getId()))
        throw new BizException(409, "WECHAT_IDENTITY_CONFLICT", "微信身份已关联到不同账号，请联系客服处理");
      if (direct != null) user = direct;
      if (user == null) {
        users.ensureUser(wechatProperties.getAppId(), openHash);
        user = users.findIdentity(wechatProperties.getAppId(), openHash);
      }
      requireActive(user);
      if (unionHash != null && users.bindUnionIdHash(user.getId(), unionHash) != 1) {
        AppUser existing = users.findByUnionIdHash(unionHash);
        if (existing == null || !existing.getId().equals(user.getId()))
          throw new BizException(409, "WECHAT_IDENTITY_CONFLICT", "微信身份已关联到不同账号，请联系客服处理");
      }
      return createSession(user.getId(), request.installationId);
    });
  }

  @Override
  public Long resolveWebIdentity(String code) {
    WechatIdentity identity = webWechat.exchange(code);
    String subjectHash = openIdHash(webProperties.getAppId(), identity.getOpenId());
    String unionHash = unionIdHash(identity.getUnionId());
    return transactions.execute(status -> {
      Long boundUserId = users.findWebIdentity(webProperties.getAppId(), subjectHash);
      AppUser shared = unionHash == null ? null : users.findByUnionIdHash(unionHash);
      if (boundUserId != null && shared != null && !boundUserId.equals(shared.getId()))
        throw new BizException(409, "WECHAT_IDENTITY_CONFLICT", "微信身份关联不一致，请联系客服处理");
      Long userId = boundUserId != null ? boundUserId : shared == null ? null : shared.getId();
      if (userId == null)
        throw new BizException(409, "WECHAT_IDENTITY_BINDING_REQUIRED", "请先使用已登录设备完成微信身份绑定");
      AppUser user = users.selectById(userId);
      requireActive(user);
      if (shared != null && boundUserId == null) {
        users.insertWebIdentity(webProperties.getAppId(), subjectHash, unionHash, userId);
        Long winner = users.findWebIdentity(webProperties.getAppId(), subjectHash);
        if (!userId.equals(winner))
          throw new BizException(409, "WECHAT_IDENTITY_CONFLICT", "微信身份已关联到不同账号");
      }
      return userId;
    });
  }

  @Override
  public void bindWebIdentity(Long userId, String code) {
    WechatIdentity identity = webWechat.exchange(code);
    String subjectHash = openIdHash(webProperties.getAppId(), identity.getOpenId());
    String unionHash = unionIdHash(identity.getUnionId());
    transactions.execute(status -> {
      AppUser user = users.selectById(userId);
      requireActive(user);
      if (unionHash != null) {
        AppUser shared = users.findByUnionIdHash(unionHash);
        if (shared != null && !userId.equals(shared.getId()))
          throw new BizException(409, "WECHAT_IDENTITY_CONFLICT", "该微信身份已关联到其他账号");
        if (users.bindUnionIdHash(userId, unionHash) != 1) {
          shared = users.findByUnionIdHash(unionHash);
          if (shared == null || !userId.equals(shared.getId()))
            throw new BizException(409, "WECHAT_IDENTITY_CONFLICT", "该微信身份已关联到其他账号");
        }
      }
      users.insertWebIdentity(webProperties.getAppId(), subjectHash, unionHash, userId);
      Long owner = users.findWebIdentity(webProperties.getAppId(), subjectHash);
      if (!userId.equals(owner))
        throw new BizException(409, "WECHAT_IDENTITY_CONFLICT", "该微信身份已关联到其他账号");
      return null;
    });
  }

  @Override
  public TokenResponse issueWebSession(Long userId) {
    return transactions.execute(status -> {
      AppUser user = users.selectById(userId);
      requireActive(user);
      return createSession(userId, "h5-" + UUID.randomUUID().toString());
    });
  }

  private TokenResponse createSession(Long userId, String installationId) {
    String refreshToken = tokens.randomRefreshToken();
    AuthSession session = new AuthSession();
    session.setClientUuid(UUID.randomUUID().toString());
    session.setUserId(userId);
    session.setInstallationId(installationId);
    session.setRefreshTokenHash(DigestUtils.sha256(refreshToken));
    session.setCreatedAt(Instant.now());
    session.setExpiresAt(Instant.now().plusSeconds(authProperties.getRefreshSeconds()));
    sessions.insert(session);
    return tokenResponse(session, refreshToken);
  }

  @Override
  // 续期主流程：锁定刷新凭据对应的会话 → 校验状态 → 记下旧凭据 → 轮换新凭据。
  public TokenResponse refresh(String refreshToken) {
    String hash = DigestUtils.sha256(refreshToken);
    TokenResponse result =
        transactions.execute(
            status -> {
              // Mapper 内部 SELECT FOR UPDATE 加行锁，使并发请求不能同时消费同一刷新令牌。
              AuthSession session = sessions.lockByRefreshHash(hash);
              if (session == null) {
                // 旧refresh再次出现时撤销整条会话。返回null后在事务外抛错，保证撤销不会被回滚。
                Long replayedId = sessions.findReplayedSession(hash);
                if (replayedId != null) {
                  sessions.revokeById(replayedId);
                }
                return null;
              }
              if (session.getRevokedAt() != null
                  || !session.getExpiresAt().isAfter(Instant.now())) {
                return null;
              }
              AppUser user = users.selectById(session.getUserId());
              if (user == null || !"active".equals(user.getAccountStatus())) {
                return null;
              }
              // 保存已消费凭据的散列，用于识别重放；数据库中不保存刷新令牌明文。
              sessions.recordUsedRefresh(hash, session.getId());
              String nextToken = tokens.randomRefreshToken();
              session.setRefreshTokenHash(DigestUtils.sha256(nextToken));
              // 绝对到期时间保持原值，不能每次刷新让会话无限续命。
              sessions.updateById(session);
              return tokenResponse(session, nextToken);
            });
    if (result == null) {
      throw new BizException(401, "AUTH_EXPIRED", "会话无效，请重新登录");
    }
    return result;
  }

  @Override
  // 退出只撤销当前用户拥有的这条会话，不删除用户，也不影响其他设备的合法会话。
  public void logout(Long userId, String sessionUuid) {
    sessions.revokeOwned(sessionUuid, userId);
  }

  @Override
  // 从数据库读取可公开的账号资料，再组装 DTO，避免把身份散列等内部字段返回客户端。
  public MeResponse me(Long userId) {
    AppUser user = users.selectById(userId);
    requireActive(user);
    return new MeResponse(
        user.getPublicUuid(),
        user.getAccountStatus(),
        user.getCloudDataEpoch(),
        false,
        user.getNickname(),
        users.hasAvatar(userId),
        user.getProfileRevision());
  }

  private TokenResponse tokenResponse(AuthSession session, String refreshToken) {
    return new TokenResponse(
        tokens.accessToken(session.getUserId(), session.getClientUuid()),
        refreshToken,
        "Bearer",
        authProperties.getAccessSeconds(),
        session.getExpiresAt());
  }

  private String openIdHash(String appId, String openId) {
    return DigestUtils.sha256(appId + ":" + openId);
  }

  private String unionIdHash(String unionId) {
    return StringUtils.hasText(unionId) ? DigestUtils.sha256("union:" + unionId) : null;
  }

  private void requireActive(AppUser user) {
    if (user == null || !"active".equals(user.getAccountStatus())) {
      throw new BizException(401, "AUTH_EXPIRED", "账户不可用，请重新登录");
    }
  }
}
