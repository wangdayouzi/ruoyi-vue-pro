package cn.iocoder.yudao.module.system.controller.admin.auth;

import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.security.config.SecurityProperties;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.system.controller.admin.auth.vo.AuthPermissionInfoRespVO;
import cn.iocoder.yudao.module.system.dal.dataobject.permission.RoleDO;
import cn.iocoder.yudao.module.system.dal.dataobject.user.AdminUserDO;
import cn.iocoder.yudao.module.system.enums.permission.RoleCodeEnum;
import cn.iocoder.yudao.module.system.service.permission.MenuService;
import cn.iocoder.yudao.module.system.service.permission.PermissionService;
import cn.iocoder.yudao.module.system.service.permission.RoleService;
import cn.iocoder.yudao.module.system.service.user.AdminUserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

class AuthControllerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private AuthController controller;
    @Mock
    private AdminUserService userService;
    @Mock
    private PermissionService permissionService;
    @Mock
    private RoleService roleService;
    @Mock
    private MenuService menuService;
    @Spy
    private SecurityProperties securityProperties = new SecurityProperties();

    private final AdminUserDO user = new AdminUserDO().setId(10L);

    @BeforeEach
    void setUp() {
        SecurityFrameworkUtils.setLoginUser(new LoginUser().setId(user.getId()), new MockHttpServletRequest());
        when(userService.getUser(user.getId())).thenReturn(user);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void requireEmailByDefaultWithoutRoles() {
        assertTrue(controller.getPermissionInfo().getData().getUser().isRequireEmailBinding());
    }

    @Test
    void skipEmailWhenDisabled() {
        securityProperties.setRequireEmailBinding(false);
        assertFalse(controller.getPermissionInfo().getData().getUser().isRequireEmailBinding());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void exemptOnlyEnabledSuperAdmin(boolean superAdminEnabled) {
        user.setEmail("admin@example.com");
        RoleDO tenantAdmin = new RoleDO().setId(1L).setCode(RoleCodeEnum.TENANT_ADMIN.getCode())
                .setStatus(CommonStatusEnum.ENABLE.getStatus());
        RoleDO superAdmin = new RoleDO().setId(2L).setCode(RoleCodeEnum.SUPER_ADMIN.getCode())
                .setStatus((superAdminEnabled ? CommonStatusEnum.ENABLE : CommonStatusEnum.DISABLE).getStatus());
        when(permissionService.getUserRoleIdListByUserId(user.getId())).thenReturn(Set.of(1L, 2L));
        when(roleService.getRoleList(Set.of(1L, 2L))).thenReturn(List.of(tenantAdmin, superAdmin));

        AuthPermissionInfoRespVO.UserVO result = controller.getPermissionInfo().getData().getUser();
        assertEquals(user.getEmail(), result.getEmail());
        assertEquals(!superAdminEnabled, result.isRequireEmailBinding());
    }

}
