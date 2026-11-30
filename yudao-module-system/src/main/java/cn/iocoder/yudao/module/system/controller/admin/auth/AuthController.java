package cn.iocoder.yudao.module.system.controller.admin.auth;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.datapermission.core.annotation.DataPermission;
import cn.iocoder.yudao.framework.security.config.SecurityProperties;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.module.system.controller.admin.auth.vo.*;
import cn.iocoder.yudao.module.system.convert.auth.AuthConvert;
import cn.iocoder.yudao.module.system.dal.dataobject.permission.MenuDO;
import cn.iocoder.yudao.module.system.dal.dataobject.permission.RoleDO;
import cn.iocoder.yudao.module.system.dal.dataobject.user.AdminUserDO;
import cn.iocoder.yudao.module.system.enums.logger.LoginLogTypeEnum;
import cn.iocoder.yudao.module.system.service.auth.AdminAuthQrcodeService;
import cn.iocoder.yudao.module.system.service.auth.AdminAuthService;
import cn.iocoder.yudao.module.system.service.oauth2.DingTalkOAuthService;
import cn.iocoder.yudao.module.system.service.permission.MenuService;
import cn.iocoder.yudao.module.system.service.permission.PermissionService;
import cn.iocoder.yudao.module.system.service.permission.RoleService;
import cn.iocoder.yudao.module.system.service.social.SocialClientService;
import cn.iocoder.yudao.module.system.service.user.AdminUserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.convertSet;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Slf4j
@Tag(name = "管理后台 - 认证")
@RestController
@RequestMapping("/system/auth")
@Validated
public class AuthController {

    @Resource
    private AdminAuthService authService;
    @Resource
    private AdminAuthQrcodeService authQrcodeService;
    @Resource
    private AdminUserService userService;
    @Resource
    private RoleService roleService;
    @Resource
    private MenuService menuService;
    @Resource
    private PermissionService permissionService;
    @Resource
    private SocialClientService socialClientService;

    @Resource
    private DingTalkOAuthService dingTalkOAuthService;

    @Resource
    private SecurityProperties securityProperties;

    @PostMapping("/login")
    @PermitAll
    @Operation(summary = "使用账号密码登录")
    public CommonResult<AuthLoginRespVO> login(@RequestBody @Valid AuthLoginReqVO reqVO) {
        return success(authService.login(reqVO));
    }

    @PostMapping("/logout")
    @PermitAll
    @Operation(summary = "登出系统")
    public CommonResult<Boolean> logout(HttpServletRequest request) {
        String token = SecurityFrameworkUtils.obtainAuthorization(request,
                securityProperties.getTokenHeader(), securityProperties.getTokenParameter());
        if (StrUtil.isNotBlank(token)) {
            authService.logout(token, LoginLogTypeEnum.LOGOUT_SELF.getType());
        }
        return success(true);
    }

    @PostMapping("/refresh-token")
    @PermitAll
    @Operation(summary = "刷新令牌")
    @Parameter(name = "refreshToken", description = "刷新令牌", required = true)
    public CommonResult<AuthLoginRespVO> refreshToken(@RequestParam("refreshToken") String refreshToken) {
        return success(authService.refreshToken(refreshToken));
    }

    @GetMapping("/get-permission-info")
    @Operation(summary = "获取登录用户的权限信息")
    @DataPermission(enable = false) // 忽略数据权限，避免因为过滤，导致无法查询用户。类似：https://t.zsxq.com/LHnrp
    public CommonResult<AuthPermissionInfoRespVO> getPermissionInfo() {
        // 1.1 获得用户信息
        AdminUserDO user = userService.getUser(getLoginUserId());
        if (user == null) {
            return success(null);
        }

        // 1.2 获得角色列表
        Set<Long> roleIds = permissionService.getUserRoleIdListByUserId(getLoginUserId());
        if (CollUtil.isEmpty(roleIds)) {
            return success(AuthConvert.INSTANCE.convert(user, Collections.emptyList(), Collections.emptyList()));
        }
        List<RoleDO> roles = roleService.getRoleList(roleIds);
        roles.removeIf(role -> !CommonStatusEnum.ENABLE.getStatus().equals(role.getStatus())); // 移除禁用的角色

        // 1.3 获得菜单列表
        Set<Long> menuIds = permissionService.getRoleMenuListByRoleId(convertSet(roles, RoleDO::getId));
        List<MenuDO> menuList = menuService.getMenuList(menuIds);
        menuList = menuService.filterDisableMenus(menuList);

        // 2. 拼接结果返回
        return success(AuthConvert.INSTANCE.convert(user, roles, menuList));
    }

    @PostMapping("/register")
    @PermitAll
    @Operation(summary = "注册用户")
    public CommonResult<AuthLoginRespVO> register(@RequestBody @Valid AuthRegisterReqVO registerReqVO) {
        return success(authService.register(registerReqVO));
    }

    // ========== 短信登录相关 ==========

    @PostMapping("/sms-login")
    @PermitAll
    @Operation(summary = "使用短信验证码登录")
    // 可按需开启限流：https://github.com/YunaiV/ruoyi-vue-pro/issues/851
    // @RateLimiter(time = 60, count = 6, keyResolver = ExpressionRateLimiterKeyResolver.class, keyArg = "#reqVO.mobile")
    public CommonResult<AuthLoginRespVO> smsLogin(@RequestBody @Valid AuthSmsLoginReqVO reqVO) {
        return success(authService.smsLogin(reqVO));
    }

    @PostMapping("/send-sms-code")
    @PermitAll
    @Operation(summary = "发送手机验证码")
    public CommonResult<Boolean> sendLoginSmsCode(@RequestBody @Valid AuthSmsSendReqVO reqVO) {
        authService.sendSmsCode(reqVO);
        return success(true);
    }

    @PostMapping("/reset-password")
    @PermitAll
    @Operation(summary = "重置密码")
    public CommonResult<Boolean> resetPassword(@RequestBody @Valid AuthResetPasswordReqVO reqVO) {
        authService.resetPassword(reqVO);
        return success(true);
    }

    @PostMapping("/dingtalk/initialize-password")
    @PermitAll
    @Operation(summary = "钉钉首次认证后设置本地登录密码")
    public CommonResult<AuthLoginRespVO> initializeDingTalkPassword(
            @RequestBody @Valid AuthDingTalkInitializePasswordReqVO reqVO) {
        return success(dingTalkOAuthService.initializePassword(reqVO.getPasswordSetupToken(), reqVO.getPassword()));
    }

    // ========== 社交登录相关 ==========

    @GetMapping("/social-auth-redirect")
    @PermitAll
    @Operation(summary = "社交授权的跳转")
    @Parameters({
            @Parameter(name = "type", description = "社交类型", required = true),
            @Parameter(name = "redirectUri", description = "回调路径")
    })
    public CommonResult<String> socialLogin(@RequestParam("type") Integer type,
                                            @RequestParam("redirectUri") String redirectUri) {
        return success(socialClientService.getAuthorizeUrl(
                type, UserTypeEnum.ADMIN.getValue(), redirectUri));
    }

    @PostMapping("/social-login")
    @PermitAll
    @Operation(summary = "社交快捷登录，使用 code 授权码", description = "适合未登录的用户，但是社交账号已绑定用户")
    public CommonResult<AuthLoginRespVO> socialQuickLogin(@RequestBody @Valid AuthSocialLoginReqVO reqVO) {
        return success(authService.socialLogin(reqVO));
    }

    // ========== 钉钉新版 OAuth2 登录 ==========

    @GetMapping("/dingtalk/authorize-url")
    @PermitAll
    @Operation(summary = "获取钉钉OAuth2授权页URL")
    @Parameter(name = "redirect", description = "登录成功后前端重定向路径，如 /h5/#/pages-core/auth/login（移动端 H5 使用；管理后台可不传）")
    public CommonResult<String> dingtalkAuthorizeUrl(@RequestParam(value = "redirect", required = false) String redirect) {
        return success(dingTalkOAuthService.buildAuthorizeUrl(redirect));
    }

    @GetMapping("/dingtalk/callback")
    @PermitAll
    @Operation(summary = "钉钉OAuth2授权回调")
    public void dingtalkCallback(@RequestParam("authCode") String authCode,
                                  @RequestParam(value = "redirect", required = false, defaultValue = "/") String redirect,
                                  @RequestParam(value = "state", required = false) String state,
                                  HttpServletResponse response) throws IOException {
        // 优先使用 state 中编码的前端重定向地址（移动端 H5 使用），否则回退到 redirect 参数
        String targetPath = dingTalkOAuthService.parseRedirectFromState(state, redirect);
        try {
            AuthLoginRespVO loginResp = dingTalkOAuthService.handleCallback(authCode);
            String tenantQuery = loginResp.getTenantId() == null ? "" : "&tenantId=" + loginResp.getTenantId();
            if (Boolean.TRUE.equals(loginResp.getPasswordSetupRequired())) {
                response.sendRedirect(dingTalkOAuthService.getFrontendUrl() + targetPath
                        + "?passwordSetupRequired=true&passwordSetupToken=" + loginResp.getPasswordSetupToken() + tenantQuery);
                return;
            }
            response.sendRedirect(dingTalkOAuthService.getFrontendUrl() + targetPath
                    + "?token=" + loginResp.getAccessToken()
                    + "&refreshToken=" + loginResp.getRefreshToken()
                    + "&expiresTime=" + loginResp.getExpiresTime() + tenantQuery);
        } catch (Exception e) {
            log.error("[DingTalkOAuth] 登录失败", e);
            // 失败时必须落到登录页：根路由需要登录态，会被路由守卫再次重定向而丢失错误信息。
            response.sendRedirect(dingTalkOAuthService.getFrontendUrl() + "/login?error="
                    + URLEncoder.encode(e.getMessage(), StandardCharsets.UTF_8)
                    + "&redirect=" + URLEncoder.encode(targetPath, StandardCharsets.UTF_8));
        }
    }

    // ========== 扫码登录相关 ==========

    @PostMapping("/create-qrcode")
    @PermitAll
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    @Operation(summary = "生成扫码登录二维码")
    public CommonResult<AuthQrcodeCreateRespVO> createAuthQrcode() {
        return success(authQrcodeService.createAuthQrcode());
    }

    @PostMapping("/confirm-qrcode")
    @Operation(summary = "手机确认扫码登录")
    public CommonResult<Boolean> confirmAuthQrcode(@RequestBody @Valid AuthQrcodeConfirmReqVO reqVO) {
        authQrcodeService.confirmAuthQrcode(reqVO.getQrcodeId(), getLoginUserId());
        return success(true);
    }

    @PostMapping("/qrcode-login")
    @PermitAll
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    @Operation(summary = "电脑轮询领取扫码登录结果")
    public CommonResult<AuthQrcodePollRespVO> qrcodeLogin(@RequestBody @Valid AuthQrcodePollReqVO reqVO) {
        return success(authService.qrcodeLogin(reqVO));
    }

}
