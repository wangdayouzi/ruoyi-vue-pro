package cn.iocoder.yudao.module.system.service.user;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.datapermission.core.annotation.DataPermission;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.system.controller.admin.dept.vo.dept.DeptListReqVO;
import cn.iocoder.yudao.module.system.controller.admin.user.vo.user.UserTenantTransferOptionsVO;
import cn.iocoder.yudao.module.system.controller.admin.user.vo.user.UserTenantTransferReqVO;
import cn.iocoder.yudao.module.system.dal.dataobject.dept.UserPostDO;
import cn.iocoder.yudao.module.system.dal.dataobject.permission.RoleDO;
import cn.iocoder.yudao.module.system.dal.dataobject.permission.UserRoleDO;
import cn.iocoder.yudao.module.system.dal.dataobject.social.SocialUserBindDO;
import cn.iocoder.yudao.module.system.dal.dataobject.social.SocialUserDO;
import cn.iocoder.yudao.module.system.dal.dataobject.tenant.TenantDO;
import cn.iocoder.yudao.module.system.dal.dataobject.user.AdminUserDO;
import cn.iocoder.yudao.module.system.dal.mysql.dept.UserPostMapper;
import cn.iocoder.yudao.module.system.dal.mysql.permission.UserRoleMapper;
import cn.iocoder.yudao.module.system.dal.mysql.social.SocialUserBindMapper;
import cn.iocoder.yudao.module.system.dal.mysql.social.SocialUserMapper;
import cn.iocoder.yudao.module.system.dal.mysql.user.AdminUserMapper;
import cn.iocoder.yudao.module.system.dal.redis.RedisKeyConstants;
import cn.iocoder.yudao.module.system.enums.permission.RoleCodeEnum;
import cn.iocoder.yudao.module.system.enums.social.SocialTypeEnum;
import cn.iocoder.yudao.module.system.service.dept.DeptService;
import cn.iocoder.yudao.module.system.service.dept.PostService;
import cn.iocoder.yudao.module.system.service.dingtalk.DingTalkAccountLookup;
import cn.iocoder.yudao.module.system.service.oauth2.OAuth2TokenService;
import cn.iocoder.yudao.module.system.service.permission.PermissionService;
import cn.iocoder.yudao.module.system.service.permission.RoleService;
import cn.iocoder.yudao.module.system.service.tenant.CompanyTenantAccountScope;
import cn.iocoder.yudao.module.system.service.tenant.TenantService;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.mzt.logapi.starter.annotation.LogRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Objects;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.convertList;
import static cn.iocoder.yudao.module.system.enums.ErrorCodeConstants.USER_COUNT_MAX;
import static cn.iocoder.yudao.module.system.enums.ErrorCodeConstants.USER_EMAIL_EXISTS;
import static cn.iocoder.yudao.module.system.enums.ErrorCodeConstants.USER_MOBILE_EXISTS;
import static cn.iocoder.yudao.module.system.enums.ErrorCodeConstants.USER_NOT_EXISTS;
import static cn.iocoder.yudao.module.system.enums.ErrorCodeConstants.USER_USERNAME_EXISTS;
import static cn.iocoder.yudao.module.system.enums.LogRecordConstants.SYSTEM_USER_TYPE;

@Service
@RequiredArgsConstructor
public class UserTenantTransferService {

    private static final long PLATFORM_TENANT_ID = 1L;

    private final AdminUserMapper userMapper;
    private final UserRoleMapper userRoleMapper;
    private final UserPostMapper userPostMapper;
    private final SocialUserMapper socialUserMapper;
    private final SocialUserBindMapper socialUserBindMapper;
    private final DeptService deptService;
    private final PostService postService;
    private final RoleService roleService;
    private final PermissionService permissionService;
    private final TenantService tenantService;
    private final OAuth2TokenService oauth2TokenService;
    private final CacheManager cacheManager;
    private final CompanyTenantAccountScope companyTenantAccountScope;
    private final DingTalkAccountLookup dingTalkAccountLookup;

    @Value("${yudao.tenant.enable:true}")
    private boolean tenantEnabled;

    @DataPermission(enable = false)
    public UserTenantTransferOptionsVO getTenantTransferOptions(Long sourceTenantId) {
        Long targetTenantId = validateTransferAccess(sourceTenantId);
        TenantDO targetTenant = tenantService.getTenant(targetTenantId);
        return TenantUtils.execute(targetTenantId, () -> {
            Integer enabled = CommonStatusEnum.ENABLE.getStatus();
            DeptListReqVO deptQuery = new DeptListReqVO();
            deptQuery.setStatus(enabled);
            return new UserTenantTransferOptionsVO(targetTenantId, targetTenant.getName(),
                    convertList(deptService.getDeptList(deptQuery),
                            dept -> new UserTenantTransferOptionsVO.Department(dept.getId(), dept.getParentId(), dept.getName())),
                    convertList(roleService.getRoleListByStatus(List.of(enabled)),
                            role -> new UserTenantTransferOptionsVO.Option(role.getId(), role.getName()), this::isTransferRole),
                    convertList(postService.getPostList(null, List.of(enabled)),
                            post -> new UserTenantTransferOptionsVO.Option(post.getId(), post.getName())));
        });
    }

    @DataPermission(enable = false)
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    @LogRecord(type = SYSTEM_USER_TYPE, subType = "迁移租户", bizNo = "{{#reqVO.userId}}",
            success = "将用户 {{#reqVO.userId}} 从租户 {{#reqVO.sourceTenantId}} 迁入 {{#reqVO.targetTenantId}}，"
                    + "目标部门 {{#reqVO.deptId}}，角色 {{#reqVO.roleIds}}，岗位 {{#reqVO.postIds}}")
    public void transferTenant(UserTenantTransferReqVO reqVO) {
        Long sourceTenantId = reqVO.sourceTenantId();
        Long targetTenantId = validateTransferAccess(sourceTenantId);
        if (!targetTenantId.equals(reqVO.targetTenantId())) {
            throw transferError("目标租户与当前迁出方向不一致");
        }
        companyTenantAccountScope.lockAccountChanges();
        AdminUserDO user = userMapper.selectOne(Wrappers.<AdminUserDO>lambdaQuery()
                .eq(AdminUserDO::getId, reqVO.userId())
                .eq(AdminUserDO::getTenantId, sourceTenantId).last("FOR UPDATE"));
        if (user == null) {
            throw exception(USER_NOT_EXISTS);
        }
        if (Objects.equals(tenantService.getTenant(sourceTenantId).getContactUserId(), user.getId())) {
            throw transferError("请先变更源租户的联系人");
        }
        if (!deptService.getDeptListByLeaderUserId(user.getId()).isEmpty()) {
            throw transferError("请先交接该用户负责的部门");
        }

        TenantUtils.execute(targetTenantId, () -> {
            if (userMapper.selectCount(AdminUserDO::getUsername, user.getUsername()) > 0) {
                throw exception(USER_USERNAME_EXISTS);
            }
            if (StrUtil.isNotBlank(user.getMobile())
                    && userMapper.selectCount(AdminUserDO::getMobile, user.getMobile()) > 0) {
                throw exception(USER_MOBILE_EXISTS);
            }
            if (StrUtil.isNotBlank(user.getEmail())
                    && userMapper.selectCount(AdminUserDO::getEmail, user.getEmail()) > 0) {
                throw exception(USER_EMAIL_EXISTS);
            }
            validateDingTalkAccount(targetTenantId, user.getDingTalkUserId(), null);
            tenantService.handleTenantInfo(tenant -> {
                if (userMapper.selectCount() >= tenant.getAccountCount()) {
                    throw exception(USER_COUNT_MAX, tenant.getAccountCount());
                }
            });
            deptService.validateDeptList(Set.of(reqVO.deptId()));
            postService.validatePostList(reqVO.postIds());
            roleService.validateRoleList(reqVO.roleIds());
            if (!roleService.getRoleList(reqVO.roleIds()).stream().allMatch(this::isTransferRole)) {
                throw transferError("请选择可分配给迁入人员的角色");
            }
        });

        transferSocialBindings(user.getId(), sourceTenantId, targetTenantId);
        userRoleMapper.deleteListByUserId(user.getId());
        userPostMapper.deleteListByUserId(user.getId());
        oauth2TokenService.removeAdminUserTokens(List.of(user.getId()));
        AdminUserDO update = new AdminUserDO().setId(user.getId()).setDeptId(reqVO.deptId()).setPostIds(reqVO.postIds());
        update.setTenantId(targetTenantId);
        if (userMapper.updateById(update) != 1) {
            throw transferError("用户归属已变化，请刷新列表后重试");
        }

        TenantUtils.execute(targetTenantId, () -> {
            userRoleMapper.deleteListByUserId(user.getId());
            userRoleMapper.insertBatch(convertList(reqVO.roleIds(),
                    roleId -> new UserRoleDO().setUserId(user.getId()).setRoleId(roleId)));
            userPostMapper.deleteListByUserId(user.getId());
            if (!reqVO.postIds().isEmpty()) {
                userPostMapper.insertBatch(convertList(reqVO.postIds(),
                        postId -> new UserPostDO().setUserId(user.getId()).setPostId(postId)));
            }
        });
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    TenantUtils.execute(sourceTenantId, () -> evictUserRoleCache(user.getId()));
                    TenantUtils.execute(targetTenantId, () -> evictUserRoleCache(user.getId()));
                }
            }
        });
    }

    private Long validateTransferAccess(Long sourceTenantId) {
        LoginUser operator = SecurityFrameworkUtils.getLoginUser();
        if (!tenantEnabled || operator == null || !Objects.equals(operator.getTenantId(), PLATFORM_TENANT_ID)
                || !Objects.equals(TenantContextHolder.getTenantId(), sourceTenantId)) {
            throw exception(GlobalErrorCodeConstants.FORBIDDEN);
        }
        TenantUtils.execute(PLATFORM_TENANT_ID, () -> {
            if (!permissionService.hasAnyRoles(operator.getId(), RoleCodeEnum.SUPER_ADMIN.getCode())) {
                throw exception(GlobalErrorCodeConstants.FORBIDDEN);
            }
        });
        Long targetTenantId = CompanyTenantAccountScope.otherTenant(sourceTenantId);
        if (targetTenantId == null) {
            throw transferError("仅支持上海与宁波之间迁移用户");
        }
        tenantService.validateTenant(sourceTenantId);
        tenantService.validateTenant(targetTenantId);
        return targetTenantId;
    }

    private boolean isTransferRole(RoleDO role) {
        return !RoleCodeEnum.isSuperAdmin(role.getCode())
                && !RoleCodeEnum.TENANT_ADMIN.getCode().equals(role.getCode());
    }

    private void transferSocialBindings(Long userId, Long sourceTenantId, Long targetTenantId) {
        List<SocialUserBindDO> bindings = socialUserBindMapper.selectListByUserIdAndUserType(userId, UserTypeEnum.ADMIN.getValue());
        for (SocialUserBindDO binding : bindings) {
            Long socialUserId = binding.getSocialUserId();
            SocialUserDO socialUser = socialUserMapper.selectOne(Wrappers.<SocialUserDO>query()
                    .eq("id", socialUserId).eq("tenant_id", sourceTenantId).last("FOR UPDATE"));
            if (socialUser == null || socialUserBindMapper.selectCount(Wrappers.<SocialUserBindDO>query()
                    .eq("social_user_id", socialUserId).eq("tenant_id", sourceTenantId)
                    .ne("id", binding.getId())) > 0) {
                throw transferError("该用户的第三方登录绑定存在共享或缺失，请先核对绑定记录");
            }
            if (Objects.equals(socialUser.getType(), SocialTypeEnum.DINGTALK.getType())) {
                validateDingTalkAccount(targetTenantId, socialUser.getOpenid(), socialUser.getOpenid());
            }
            TenantUtils.execute(targetTenantId, () -> {
                if (socialUserMapper.selectCount(Wrappers.<SocialUserDO>query().eq("tenant_id", targetTenantId)
                        .eq("type", socialUser.getType()).eq("openid", socialUser.getOpenid())) > 0) {
                    throw transferError("目标租户已有相同的第三方登录身份");
                }
            });
            int socialRows = socialUserMapper.update(null, Wrappers.<SocialUserDO>update()
                    .eq("id", socialUserId).eq("tenant_id", sourceTenantId).set("tenant_id", targetTenantId));
            int bindingRows = socialUserBindMapper.update(null, Wrappers.<SocialUserBindDO>update()
                    .eq("id", binding.getId()).eq("tenant_id", sourceTenantId).set("tenant_id", targetTenantId));
            if (socialRows != 1 || bindingRows != 1) {
                throw transferError("第三方登录绑定已变化，请刷新后重试");
            }
        }
    }

    private void validateDingTalkAccount(Long tenantId, String dingTalkUserId, String openid) {
        if ((StrUtil.isNotBlank(dingTalkUserId) || StrUtil.isNotBlank(openid))
                && !dingTalkAccountLookup.findAccounts(tenantId, tenantId, dingTalkUserId, openid).isEmpty()) {
            throw transferError("目标租户已有相同钉钉身份的账号");
        }
    }

    private void evictUserRoleCache(Long userId) {
        Cache cache = cacheManager.getCache(RedisKeyConstants.USER_ROLE_ID_LIST);
        if (cache != null) {
            cache.evict(userId);
        }
    }

    private ServiceException transferError(String message) {
        return new ServiceException(GlobalErrorCodeConstants.BAD_REQUEST.getCode(), message);
    }
}
