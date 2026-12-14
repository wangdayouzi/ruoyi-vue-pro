package cn.iocoder.yudao.module.system.sync.service;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.system.dal.dataobject.dept.DeptDO;
import cn.iocoder.yudao.module.system.dal.dataobject.permission.RoleDO;
import cn.iocoder.yudao.module.system.dal.dataobject.permission.UserRoleDO;
import cn.iocoder.yudao.module.system.dal.dataobject.social.SocialClientDO;
import cn.iocoder.yudao.module.system.dal.dataobject.social.SocialUserBindDO;
import cn.iocoder.yudao.module.system.dal.dataobject.social.SocialUserDO;
import cn.iocoder.yudao.module.system.dal.dataobject.user.AdminUserDO;
import cn.iocoder.yudao.module.system.dal.mysql.dept.DeptMapper;
import cn.iocoder.yudao.module.system.dal.mysql.permission.RoleMapper;
import cn.iocoder.yudao.module.system.dal.mysql.permission.UserRoleMapper;
import cn.iocoder.yudao.module.system.dal.mysql.social.SocialUserBindMapper;
import cn.iocoder.yudao.module.system.dal.mysql.social.SocialUserMapper;
import cn.iocoder.yudao.module.system.dal.mysql.user.AdminUserMapper;
import cn.iocoder.yudao.module.system.enums.social.SocialTypeEnum;
import cn.iocoder.yudao.module.system.service.dingtalk.DingTalkAccountLookup;
import cn.iocoder.yudao.module.system.service.tenant.CompanyTenantAccountScope;
import cn.iocoder.yudao.module.system.sync.dto.ThirdPartyDeptDTO;
import cn.iocoder.yudao.module.system.sync.dto.ThirdPartyUserDTO;
import cn.iocoder.yudao.module.system.sync.strategy.DingTalkSyncStrategy;
import cn.iocoder.yudao.module.system.sync.strategy.ThirdPartySyncStrategy;
import com.xkcoding.justauth.autoconfigure.JustAuthProperties;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import me.zhyd.oauth.config.AuthConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;

/**
 * 第三方平台同步服务
 *
 * 负责将第三方平台拉取到的部门/用户数据映射到本地表。
 * 策略：只做新增+更新，不做删除。
 *
 * @author yudao
 */
@Service
@Slf4j
public class ThirdPartySyncService {

    @Resource
    private DeptMapper deptMapper;

    @Resource
    private AdminUserMapper adminUserMapper;

    @Resource
    private SocialUserMapper socialUserMapper;

    @Resource
    private SocialUserBindMapper socialUserBindMapper;

    @Resource
    private CompanyTenantAccountScope companyTenantAccountScope;

    @Resource
    private DingTalkAccountLookup dingTalkAccountLookup;

    @Resource
    private UserRoleMapper userRoleMapper;

    @Resource
    private RoleMapper roleMapper;

    @Autowired(required = false)
    private JustAuthProperties justAuthProperties; // 复用 justauth 配置（与 OAuth 登录共用）

    @Resource
    private TransactionTemplate transactionTemplate;

    @Resource
    private PasswordEncoder passwordEncoder;

    /**
     * 同步部门挂载的本地父部门ID，不配置则默认挂到根部门(0)
     */
    @Value("${yudao.sync.parent-dept-id:0}")
    private Long syncParentDeptId;

    /**
     * 同步用户默认分配的角色标识
     */
    @Value("${yudao.sync.default-role-code:normal}")
    private String defaultRoleCode;

    /**
     * 通讯录完整同步后，是否自动停用钉钉中已不存在的账号（默认开启，出问题可配置 false 关闭）
     *
     * 停用前会按 userid 向钉钉复核 60121：人仍存在（含调岗到另一个租户的部门）或复核失败，都会保留账号。
     */
    @Value("${yudao.sync.dingtalk.auto-disable:true}")
    private boolean dingTalkAutoDisable;

    public Map<Long, String> syncDingTalkTenants(DingTalkSyncStrategy strategy, List<Long> tenantIds) {
        Map<Long, String> results = new LinkedHashMap<>();
        if (tenantIds.isEmpty()) {
            return results;
        }
        SocialClientDO client = buildClientFromJustAuth(strategy.getSocialType());
        if (client == null || !strategy.validate(client)) {
            String reason = client == null ? "跳过：justauth.type 未配置" : "跳过：钉钉客户端验证失败";
            log.warn("[sync][DINGTALK] {}", reason);
            tenantIds.forEach(tenantId -> results.put(tenantId, reason));
            return results;
        }
        Map<Long, DingTalkSyncStrategy.TenantDirectory> directories = strategy.collectTenantDirectories(client, tenantIds);
        for (Map.Entry<Long, DingTalkSyncStrategy.TenantDirectory> entry : directories.entrySet()) {
            Long tenantId = entry.getKey();
            TenantUtils.execute(tenantId, () -> {
                results.put(tenantId, sync(strategy, client, entry.getValue()));
            });
        }
        return results;
    }

    /**
     * 执行同步
     * 部门、用户各自独立事务，一方失败不影响另一方
     *
     * @return 本轮同步结果的简短说明，会写入定时任务的执行日志，便于区分“跳过 / 失败 / 完成”
     */
    public String sync(ThirdPartySyncStrategy strategy) {
        Integer socialType = strategy.getSocialType();
        SocialTypeEnum typeEnum = SocialTypeEnum.valueOfType(socialType);
        log.info("[sync][{}] 开始", typeEnum);

        if (strategy instanceof DingTalkSyncStrategy dingTalk && !dingTalk.shouldSyncCurrentTenant()) {
            log.info("[sync][DINGTALK] 当前租户未配置通讯录同步范围，跳过");
            return "跳过：当前租户未配置通讯录同步范围";
        }
        SocialClientDO client = buildClientFromJustAuth(socialType);
        if (client == null) {
            log.warn("[sync][{}] justauth.type 未配置，跳过", typeEnum);
            return "跳过：justauth.type 未配置";
        }
        if (!strategy.validate(client)) {
            log.warn("[sync][{}] 验证失败，跳过", typeEnum);
            return "跳过：钉钉客户端验证失败";
        }

        return sync(strategy, client, null);
    }

    private String sync(ThirdPartySyncStrategy strategy, SocialClientDO client,
                        DingTalkSyncStrategy.TenantDirectory directory) {
        Integer socialType = strategy.getSocialType();
        SocialTypeEnum typeEnum = SocialTypeEnum.valueOfType(socialType);
        // 部门和人员各自独立事务写入。
        List<ThirdPartyDeptDTO> deptList;
        boolean departmentsComplete = false;
        Set<String> otherDeptIds = Set.of();
        try {
            if (strategy instanceof DingTalkSyncStrategy dingTalk) {
                DingTalkSyncStrategy.DepartmentFetchResult result = directory == null
                        ? dingTalk.fetchDepartmentsWithResult(client) : directory.departments();
                departmentsComplete = result.complete();
                otherDeptIds = result.otherDeptIds();
                deptList = transactionTemplate.execute(status -> syncDepts(result.departments(), socialType));
            } else {
                deptList = transactionTemplate.execute(status -> syncDepts(strategy, client, socialType));
            }
        } catch (Exception e) {
            log.error("[sync][{}] 部门同步失败", typeEnum, e);
            return "失败：部门同步异常(" + e.getClass().getSimpleName() + ")";
        }
        // 部门为空时用户同步没有意义，这里区分“拉取不完整”和“确实没有部门”，并写入定时任务日志
        if (CollUtil.isEmpty(deptList)) {
            if (!departmentsComplete) {
                log.error("[sync][{}] 通讯录部门拉取不完整，本轮跳过部门与用户同步，请检查钉钉接口限流/网络/权限", typeEnum);
                return "跳过：通讯录部门拉取不完整";
            }
            log.info("[sync][{}] 无部门数据", typeEnum);
            return "完成：无部门数据";
        }
        log.info("[sync][{}] 部门同步完成，获得 {} 个部门，开始用户同步", typeEnum, deptList.size());

        final List<ThirdPartyDeptDTO> syncedDeptList = deptList;
        final boolean directoryComplete = departmentsComplete;
        final Set<String> otherCompanyDepartments = otherDeptIds;
        UserSyncResult userResult;
        try {
            TransactionTemplate userTransaction = transactionTemplate;
            if (strategy instanceof DingTalkSyncStrategy dingTalk && dingTalk.getOtherCompanyTenantId() != null) {
                userTransaction = new TransactionTemplate(
                        Objects.requireNonNull(transactionTemplate.getTransactionManager()), transactionTemplate);
                userTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            }
            userResult = userTransaction.execute(status ->
                    syncUsers(strategy, client, socialType, syncedDeptList, directoryComplete, otherCompanyDepartments,
                            directory == null ? null : directory.users()));
        } catch (Exception e) {
            log.error("[sync][{}] 用户同步失败", typeEnum, e);
            return "失败：用户同步异常(" + e.getClass().getSimpleName() + ")";
        }

        log.info("[sync][{}] 完成", typeEnum);
        int userCount = userResult != null ? userResult.userCount() : 0;
        boolean usersComplete = userResult == null || userResult.complete();
        return "完成：部门 " + deptList.size() + " 个，用户 " + userCount + " 个"
                + (usersComplete ? "" : "（用户拉取不完整）");
    }

    /**
     * 从 justauth 配置构建 SocialClientDO（复用 application-{profile}.yaml 中的 justauth.type.XXX 配置）
     */
    private SocialClientDO buildClientFromJustAuth(Integer socialType) {
        if (justAuthProperties == null) return null;
        SocialTypeEnum typeEnum = SocialTypeEnum.valueOfType(socialType);
        if (typeEnum == null) return null;

        AuthConfig authConfig = justAuthProperties.getType().get(typeEnum.name());
        if (authConfig == null || authConfig.getClientId() == null || authConfig.getClientSecret() == null) {
            return null;
        }

        SocialClientDO client = new SocialClientDO();
        client.setName(typeEnum.name() + "同步(justauth配置)");
        client.setSocialType(socialType);
        client.setClientId(authConfig.getClientId());
        client.setClientSecret(authConfig.getClientSecret());
        return client;
    }

    /**
     * 同步部门
     */
    private List<ThirdPartyDeptDTO> syncDepts(ThirdPartySyncStrategy strategy, SocialClientDO client, Integer socialType) {
        return syncDepts(strategy.fetchDepartments(client), socialType);
    }

    private List<ThirdPartyDeptDTO> syncDepts(List<ThirdPartyDeptDTO> deptList, Integer socialType) {
        if (CollUtil.isEmpty(deptList)) {
            log.info("[sync][{}] 无部门数据", SocialTypeEnum.valueOfType(socialType));
            return deptList;
        }

        // sourceDeptId → DeptDO 映射（用于后续设置 parentId）
        Map<String, DeptDO> sourceDeptMap = new LinkedHashMap<>();

        // 预先收集已有的映射
        List<DeptDO> existingDepts = deptMapper.selectList();
        Long parentDeptId = syncParentDeptId;
        if (SocialTypeEnum.DINGTALK.getType().equals(socialType) && DingTalkSyncStrategy.isShanghaiTenant()) {
            DeptDO root = deptMapper.selectByParentIdAndName(0L, "上海");
            if (root == null || StrUtil.isNotBlank(root.getSourceDeptId())) {
                throw new IllegalStateException("上海租户缺少上海主部门，请先执行租户初始化");
            }
            parentDeptId = root.getId();
        }
        for (DeptDO d : existingDepts) {
            if (StrUtil.isNotBlank(d.getSourceDeptId())) {
                sourceDeptMap.put(d.getSourceDeptId(), d);
            }
        }

        for (ThirdPartyDeptDTO dto : deptList) {
            DeptDO existing = deptMapper.selectBySourceTypeAndSourceDeptId(socialType, dto.getSourceDeptId());
            if (existing != null) {
                // 更新
                existing.setName(dto.getName());
                existing.setSort(dto.getSort());
                // 父部门：查找第三方父部门映射到的本地部门ID
                resolveParentId(existing, dto.getSourceParentId(), sourceDeptMap, parentDeptId);
                deptMapper.updateById(existing);
                sourceDeptMap.put(dto.getSourceDeptId(), existing);
            } else {
                // 新增
                DeptDO newDept = new DeptDO();
                newDept.setName(dto.getName());
                newDept.setSort(dto.getSort() != null ? dto.getSort() : 0);
                newDept.setSourceType(socialType);
                newDept.setSourceDeptId(dto.getSourceDeptId());
                newDept.setStatus(0); // 正常
                resolveParentId(newDept, dto.getSourceParentId(), sourceDeptMap, parentDeptId);
                deptMapper.insert(newDept);
                sourceDeptMap.put(dto.getSourceDeptId(), newDept);
                log.info("[sync][{}] 新增部门: name={}, sourceDeptId={}, localId={}, createTime={}",
                        SocialTypeEnum.valueOfType(socialType), dto.getName(), dto.getSourceDeptId(),
                        newDept.getId(), newDept.getCreateTime());
            }
        }

        log.info("[sync][{}] 部门同步完成，共 {} 条", SocialTypeEnum.valueOfType(socialType), deptList.size());
        return deptList;
    }

    /**
     * 解析父部门：将第三方 parentId 映射为本地 deptId
     */
    private void resolveParentId(DeptDO dept, String sourceParentId, Map<String, DeptDO> sourceDeptMap,
                                 Long parentDeptId) {
        // 钉钉根部门(0/1) → 映射到配置的本地父部门
        if (StrUtil.isBlank(sourceParentId) || "0".equals(sourceParentId) || "1".equals(sourceParentId)) {
            dept.setParentId(parentDeptId);
            return;
        }
        DeptDO parent = sourceDeptMap.get(sourceParentId);
        if (parent != null) {
            dept.setParentId(parent.getId());
        } else {
            dept.setParentId(parentDeptId); // 兜底挂到配置的父部门
        }
    }

    /**
     * 同步用户
     */
    private UserSyncResult syncUsers(ThirdPartySyncStrategy strategy, SocialClientDO client,
                            Integer socialType, List<ThirdPartyDeptDTO> deptList, boolean departmentsComplete,
                            Set<String> otherDeptIds, DingTalkSyncStrategy.UserFetchResult collectedUsers) {
        // 优先使用带 deptList 的重载（避免重复拉取部门）
        List<ThirdPartyUserDTO> userList;
        // 非钉钉策略没有完整性校验，按完整处理
        boolean usersComplete = true;
        if (strategy instanceof DingTalkSyncStrategy dts) {
            DingTalkSyncStrategy.UserFetchResult result = collectedUsers == null
                    ? dts.fetchUsersWithResult(client, deptList, otherDeptIds) : collectedUsers;
            userList = result.users();
            usersComplete = result.complete();
        } else {
            userList = strategy.fetchUsers(client);
        }

        if (CollUtil.isEmpty(userList)) {
            log.info("[sync][{}] 无用户数据", SocialTypeEnum.valueOfType(socialType));
            return new UserSyncResult(0, usersComplete);
        }
        log.info("[sync][{}] 拉取到 {} 个用户, 开始写入", SocialTypeEnum.valueOfType(socialType), userList.size());

        RoleDO defaultRole = StrUtil.isBlank(defaultRoleCode) ? null : roleMapper.selectByCode(defaultRoleCode);
        boolean provisionUsers = !(strategy instanceof DingTalkSyncStrategy dingTalk)
                || dingTalk.shouldProvisionUsers();
        Long otherTenantId = strategy instanceof DingTalkSyncStrategy dingTalk
                ? dingTalk.getOtherCompanyTenantId() : null;
        Long tenantId = TenantContextHolder.getTenantId();
        if (otherTenantId != null) {
            companyTenantAccountScope.lockAccountChanges();
        }
        int skippedOtherTenant = 0;
        int skippedIdentityConflict = 0;
        int skippedWithoutRole = 0;
        int skippedWithoutBinding = 0;

        // 预加载现有 sourceDeptId → DeptDO 映射
        Map<String, DeptDO> sourceDeptMap = new HashMap<>();
        for (DeptDO d : deptMapper.selectList()) {
            if (StrUtil.isNotBlank(d.getSourceDeptId())) {
                sourceDeptMap.put(d.getSourceDeptId(), d);
            }
        }

        for (ThirdPartyUserDTO dto : userList) {
            String openid = StrUtil.blankToDefault(dto.getOpenid(), dto.getSourceUserId());
            List<AdminUserDO> knownAccounts = otherTenantId == null ? List.of()
                    : dingTalkAccountLookup.findAccounts(tenantId, otherTenantId, dto.getSourceUserId(), openid);
            if (knownAccounts.size() > 1) {
                skippedIdentityConflict++;
                continue;
            }
            AdminUserDO knownAccount = CollUtil.getFirst(knownAccounts);
            if (knownAccount != null && !Objects.equals(tenantId, knownAccount.getTenantId())) {
                skippedOtherTenant++;
                continue;
            }

            // 1. 查 social_user 是否已有该钉钉用户
            SocialUserDO socialUser = socialUserMapper.selectByTypeAndOpenid(socialType, dto.getSourceUserId());
            if (socialUser == null) {
                socialUser = socialUserMapper.selectByTypeAndOpenid(socialType, openid);
            }

            SocialUserBindDO bind = socialUser == null ? null
                    : socialUserBindMapper.selectByUserTypeAndSocialUserId(UserTypeEnum.ADMIN.getValue(), socialUser.getId());
            boolean bindValid = bind != null && adminUserMapper.selectById(bind.getUserId()) != null;
            if (knownAccount != null && (!bindValid || !Objects.equals(knownAccount.getId(), bind.getUserId()))) {
                skippedIdentityConflict++;
                continue;
            }

            if (socialUser == null && !provisionUsers) {
                skippedWithoutBinding++;
                continue;
            }

            if (socialUser != null) {
                // 2. 已有 social_user → 查绑定
                if (bindValid) {
                    // 绑定有效 → 更新用户信息
                    // 上海、宁波已有账号的部门以系统维护的归属为准。
                    Long deptId = otherTenantId == null ? resolveUserDepartment(dto, sourceDeptMap) : null;
                    updateSystemUser(bind.getUserId(), dto, deptId, socialType);
                } else {
                    if (!provisionUsers) {
                        skippedWithoutBinding++;
                        continue;
                    }
                    if (defaultRole == null) {
                        skippedWithoutRole++;
                        continue;
                    }
                    // 绑定失效（用户被删了） → 清理旧绑定，走新建流程
                    if (bind != null) {
                        socialUserBindMapper.deleteById(bind.getId());
                        log.info("[sync][{}] 检测到孤立绑定已清理: socialUserId={}, oldUserId={}",
                                SocialTypeEnum.valueOfType(socialType), socialUser.getId(), bind.getUserId());
                    }
                    // 重新创建用户 + 绑定
                    Long userId = createSystemUser(dto, sourceDeptMap, socialType, defaultRole.getId());
                    createBind(userId, socialUser.getId(), socialType);
                    log.info("[sync][{}] 重新创建用户: nickname={}, userId={}",
                            SocialTypeEnum.valueOfType(socialType), dto.getNickname(), userId);
                }
                // 更新 social_user 信息
                socialUser.setNickname(dto.getNickname());
                socialUser.setAvatar(dto.getAvatar());
                socialUser.setOpenid(openid);
                socialUserMapper.updateById(socialUser);
            } else {
                if (defaultRole == null) {
                    skippedWithoutRole++;
                    continue;
                }
                // 3. 不存在 → 三连创建
                log.info("[sync][{}] 新增用户: nickname={}, sourceUserId={}, openid={}",
                        SocialTypeEnum.valueOfType(socialType), dto.getNickname(), dto.getSourceUserId(), openid);
                Long userId = createSystemUser(dto, sourceDeptMap, socialType, defaultRole.getId());
                Long socialUserId = createSocialUser(socialType, openid, dto);
                createBind(userId, socialUserId, socialType);
                log.info("[sync][{}] 用户创建完成: nickname={}, userId={}, socialUserId={}",
                        SocialTypeEnum.valueOfType(socialType), dto.getNickname(), userId, socialUserId);
            }
        }

        if (skippedOtherTenant > 0) {
            log.info("[sync][DINGTALK] 已跳过 {} 个在租户 {} 有账号的人员", skippedOtherTenant, otherTenantId);
        }
        if (skippedIdentityConflict > 0) {
            log.warn("[sync][DINGTALK] 已跳过 {} 个账号身份冲突或绑定待核对的人员", skippedIdentityConflict);
        }
        if (skippedWithoutBinding > 0) {
            log.info("[sync][DINGTALK] 由管理员开通账号并由用户自行绑定，已跳过 {} 个未绑定人员", skippedWithoutBinding);
        }
        if (skippedWithoutRole > 0) {
            log.warn("[sync][{}] 同步默认角色不存在，roleCode={}，跳过 {} 个待创建账号",
                    SocialTypeEnum.valueOfType(socialType), defaultRoleCode, skippedWithoutRole);
        }
        if (strategy instanceof DingTalkSyncStrategy dingTalk) {
            if (!dingTalkAutoDisable) {
                log.info("[sync][DINGTALK] 已关闭自动停用（yudao.sync.dingtalk.auto-disable=false），本轮不停用缺失账号");
            } else if (departmentsComplete && usersComplete) {
                // 按部门范围同步时也允许停用：停用依据是 isUserNotFound 按 userid 向钉钉复核 60121，
                // 与本轮同步范围无关——人还在钉钉（含调到另一个租户的部门）不会被停用，复核失败也会保留账号。
                disableMissingDingTalkUsers(dingTalk, client, userList);
            } else {
                log.warn("[sync][DINGTALK] 通讯录拉取不完整，跳过自动停用");
            }
            // 用户拉取不完整时，本轮结果可能缺人（缺的人不会更新、也不会被停用），单独记一条 error 便于排查
            if (!usersComplete) {
                log.error("[sync][DINGTALK] 通讯录用户拉取不完整，本轮仅处理 {} 个用户，可能缺少部分部门的人员，请检查钉钉接口限流/网络",
                        userList.size());
            }
        }
        log.info("[sync][{}] 用户同步完成，共 {} 条", SocialTypeEnum.valueOfType(socialType), userList.size());
        return new UserSyncResult(userList.size(), usersComplete);
    }

    /**
     * 用户同步结果：已处理人数 + 拉取是否完整（不完整时定时任务日志会标注）
     */
    private record UserSyncResult(int userCount, boolean complete) {}

    private void disableMissingDingTalkUsers(DingTalkSyncStrategy strategy, SocialClientDO client,
                                            List<ThirdPartyUserDTO> userList) {
        Set<String> seen = new HashSet<>();
        userList.forEach(user -> seen.add(user.getSourceUserId()));
        for (AdminUserDO user : adminUserMapper.selectEnabledDingTalkUsers()) {
            String dingTalkUserId = user.getDingTalkUserId();
            if (StrUtil.isBlank(dingTalkUserId) || seen.contains(dingTalkUserId)
                    || !strategy.isUserNotFound(client, dingTalkUserId)) {
                continue;
            }
            if (adminUserMapper.disableDingTalkUser(user.getId(), dingTalkUserId) > 0) {
                log.info("[sync][DINGTALK] 钉钉返回60121，已停用: userId={}, employeeNo={}",
                        user.getId(), user.getEmployeeNo());
            }
        }
        disableMissingLegacyDingTalkUsers(strategy, client, userList);
    }

    private void disableMissingLegacyDingTalkUsers(DingTalkSyncStrategy strategy, SocialClientDO client,
                                                  List<ThirdPartyUserDTO> userList) {
        Set<Long> boundUsers = new HashSet<>();
        for (SocialUserBindDO bind : socialUserBindMapper.selectListByUserTypeAndSocialType(
                2, SocialTypeEnum.DINGTALK.getType())) {
            boundUsers.add(bind.getUserId());
        }
        if (boundUsers.isEmpty()) {
            return;
        }
        Set<String> seenMobiles = new HashSet<>();
        Set<String> seenNames = new HashSet<>();
        for (ThirdPartyUserDTO user : userList) {
            seenMobiles.add(user.getMobile());
            seenNames.add(user.getNickname());
        }
        for (AdminUserDO user : adminUserMapper.selectEnabledUsersWithoutDingTalkId(boundUsers)) {
            String mobile = user.getMobile();
            if (mobile == null || !mobile.matches("1[3-9][0-9]{9}") || seenMobiles.contains(mobile)
                    || seenNames.contains(user.getNickname()) || !strategy.isUserNotFoundByMobile(client, mobile)) {
                continue;
            }
            if (adminUserMapper.disableLegacyDingTalkUser(user.getId(), mobile) > 0) {
                log.info("[sync][DINGTALK] 旧绑定手机号复查返回60121，已停用: userId={}, employeeNo={}",
                        user.getId(), user.getEmployeeNo());
            }
        }
    }

    /**
     * 创建系统用户
     */
    private Long createSystemUser(ThirdPartyUserDTO dto, Map<String, DeptDO> sourceDeptMap, Integer socialType,
                                  Long defaultRoleId) {
        AdminUserDO user = new AdminUserDO();
        // 用户名优先用手机号，没有则用 sourceUserId
        String username = StrUtil.isNotBlank(dto.getMobile()) ? dto.getMobile() : dto.getSourceUserId();
        user.setUsername(username);
        user.setNickname(dto.getNickname());
        user.setMobile(dto.getMobile());
        user.setEmail(dto.getEmail());
        user.setAvatar(dto.getAvatar());
        if (SocialTypeEnum.DINGTALK.getType().equals(socialType)) {
            user.setEmployeeNo(dto.getEmployeeNo());
            user.setDingTalkUserId(dto.getSourceUserId());
            user.setDingTalkLastSeenTime(LocalDateTime.now());
        }
        // 不为同步账户设置可预测的共享初始密码；首次钉钉认证后由用户自行设置本地密码。
        user.setPassword(passwordEncoder.encode(IdUtil.fastSimpleUUID()));
        user.setPasswordInitialized(false);
        user.setStatus(0); // 新同步账号默认启用，后续启停由管理员维护。

        user.setDeptId(resolveUserDepartment(dto, sourceDeptMap));

        adminUserMapper.insert(user);
        // 分配默认角色
        if (defaultRoleId != null && defaultRoleId > 0) {
            UserRoleDO userRole = new UserRoleDO();
            userRole.setUserId(user.getId());
            userRole.setRoleId(defaultRoleId);
            userRoleMapper.insert(userRole);
        }
        log.info("[sync] 创建系统用户: username={}, id={}, roleId={}", username, user.getId(), defaultRoleId);
        return user.getId();
    }

    /**
     * 更新系统用户
     */
    private void updateSystemUser(Long userId, ThirdPartyUserDTO dto, Long deptId, Integer socialType) {
        AdminUserDO user = adminUserMapper.selectById(userId);
        if (user == null) return;
        user.setNickname(dto.getNickname());
        if (StrUtil.isNotBlank(dto.getMobile())) user.setMobile(dto.getMobile());
        // 邮箱：仅当本地邮箱为空时用钉钉邮箱填充，避免覆盖用户已维护的邮箱
        String oldEmail = user.getEmail();
        boolean emailWritten = StrUtil.isBlank(oldEmail) && StrUtil.isNotBlank(dto.getEmail());
        if (emailWritten) user.setEmail(dto.getEmail());
        if (StrUtil.isNotBlank(dto.getAvatar())) user.setAvatar(dto.getAvatar());
        if (SocialTypeEnum.DINGTALK.getType().equals(socialType)) {
            if (StrUtil.isNotBlank(dto.getEmployeeNo())) user.setEmployeeNo(dto.getEmployeeNo());
            user.setDingTalkUserId(dto.getSourceUserId());
            user.setDingTalkLastSeenTime(LocalDateTime.now());
        }
        // TODO 诊断用日志：确认本次同步邮箱是否有值、是否写入（排查同步邮箱不生效）
        log.info("[sync][用户更新] userId={}, nickname={}, 本地邮箱={}, 待写入邮箱={}, 是否写入={}",
                userId, dto.getNickname(), oldEmail, dto.getEmail(), emailWritten);
        if (deptId != null) {
            user.setDeptId(deptId);
        }
        // 同步只更新资料，账号启停由管理员维护，避免覆盖同步期间的人工操作。
        user.setStatus(null);
        adminUserMapper.updateById(user);
    }

    private Long resolveUserDepartment(ThirdPartyUserDTO dto, Map<String, DeptDO> sourceDeptMap) {
        for (String sourceDeptId : CollUtil.emptyIfNull(dto.getDeptIds())) {
            DeptDO dept = sourceDeptMap.get(sourceDeptId);
            if (dept != null) {
                return dept.getId();
            }
        }
        return null;
    }

    /**
     * 创建社交用户记录
     */
    private Long createSocialUser(Integer socialType, String openid, ThirdPartyUserDTO dto) {
        SocialUserDO socialUser = new SocialUserDO();
        socialUser.setType(socialType);
        socialUser.setOpenid(openid);
        socialUser.setNickname(dto.getNickname());
        socialUser.setAvatar(dto.getAvatar());
        socialUser.setToken("");          // NOT NULL
        socialUser.setRawTokenInfo("{}"); // NOT NULL
        socialUser.setRawUserInfo("{}");  // NOT NULL
        socialUser.setCode("");           // NOT NULL
        socialUser.setState("");          // NOT NULL
        socialUserMapper.insert(socialUser);
        return socialUser.getId();
    }

    /**
     * 创建绑定记录
     */
    private void createBind(Long userId, Long socialUserId, Integer socialType) {
        SocialUserBindDO bind = SocialUserBindDO.builder()
                .userId(userId)
                .userType(2) // 管理后台用户
                .socialUserId(socialUserId)
                .socialType(socialType)
                .build();
        socialUserBindMapper.insert(bind);
    }

}
