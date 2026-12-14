package cn.iocoder.yudao.module.system.sync.strategy;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.system.dal.dataobject.social.SocialClientDO;
import cn.iocoder.yudao.module.system.enums.social.SocialTypeEnum;
import cn.iocoder.yudao.module.system.service.tenant.CompanyTenantAccountScope;
import cn.iocoder.yudao.module.system.sync.dto.ThirdPartyDeptDTO;
import cn.iocoder.yudao.module.system.sync.dto.ThirdPartyUserDTO;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static cn.iocoder.yudao.module.system.service.tenant.CompanyTenantAccountScope.NINGBO_TENANT_ID;
import static cn.iocoder.yudao.module.system.service.tenant.CompanyTenantAccountScope.SHANGHAI_TENANT_ID;

/**
 * 钉钉同步策略实现
 *
 * 调用钉钉开放平台 API，拉取部门列表和用户列表。
 * API 文档：https://open.dingtalk.com/document/
 *
 * <h4>需要调用的开放平台接口</h4>
 * <pre>
 * 1. 基础鉴权
 *    GET  /gettoken                          — 获取 access_token，有效期 7200s
 *
 * 2. 部门同步（listsub 接口，一次返回子部门完整信息，避免 N+1 QPS 问题）
 *    POST /topapi/v2/department/listsub       — 获取子部门列表（含 id/name/parent_id/order），参数 dept_id
 *
 * 3. 用户同步
 *    POST /topapi/user/listsimple            — 分页获取部门下用户（userid/name），参数 dept_id/cursor/size
 *    POST /topapi/v2/user/get                — 获取用户详情（手机号/邮箱/unionid），参数 userid
 *
 * 4. 钉钉后台需开通的权限 scope
 *    qyapi_gettoken                          获取 access_token
 *    qyapi_get_department_list               通讯录部门列表读取（listsub 接口）
 *    qyapi_get_user_list                     通讯录用户列表读取（listsimple 接口）
 *    qyapi_get_user_detail                   通讯录用户详情读取（get 接口）
 * </pre>
 *
 * @author yudao
 */
@Component
@Slf4j
public class DingTalkSyncStrategy implements ThirdPartySyncStrategy {


    private static final Set<String> NINGBO_DEPT_ROOTS = Set.of(
            "266254957", "748274882", "659876969", "468266203", "478790594",
            "479093407", "658813345", "894319436", "913039529", "1122020031");
    private static final Set<String> SHANGHAI_DEPT_ROOTS = Set.of(
            "748887050", "851159545", "755445910", "756022046",
            "658864359", "934594306", "1093715053", "1121786032");

    @Value("${yudao.tenant.enable:false}")
    private boolean tenantEnabled;
    public boolean shouldSyncCurrentTenant() {
        if (!tenantEnabled) return true;
        Long tenantId = TenantContextHolder.getTenantId();
        return tenantId != null
                && (tenantId == NINGBO_TENANT_ID || tenantId == SHANGHAI_TENANT_ID);
    }

    public Long getOtherCompanyTenantId() {
        if (!tenantEnabled || !shouldSyncCurrentTenant()) {
            return null;
        }
        return CompanyTenantAccountScope.otherTenant(TenantContextHolder.getTenantId());
    }

    public boolean shouldProvisionUsers() {
        return !tenantEnabled || !isShanghaiTenant();
    }

    public static boolean isShanghaiTenant() {
        return Long.valueOf(SHANGHAI_TENANT_ID).equals(TenantContextHolder.getTenantId());
    }

    // ---------- 钉钉 API 地址 ----------
    private static final String GET_TOKEN_URL        = "https://api.dingtalk.com/v1.0/oauth2/accessToken";
    private static final String DEPT_LISTSUB_URL     = "https://oapi.dingtalk.com/topapi/v2/department/listsub";
    private static final String USER_LIST_URL        = "https://oapi.dingtalk.com/topapi/user/listsimple";
    private static final String USER_DETAIL_URL      = "https://oapi.dingtalk.com/topapi/v2/user/get";

    // ---------- QPS 控制 ----------
    /** 同一应用的各租户共享短期部门快照，避免重复遍历整棵树。 */
    private static final long DEPARTMENT_TREE_REUSE_MS = 30_000;
    private static final long DEPARTMENT_FAILURE_REUSE_MS = 5_000;
    private static final long DIRECTORY_REQUEST_INTERVAL_MS = 200;
    private static final int DIRECTORY_TIMEOUT_MS = 10_000;
    private final Object directoryRequestLock = new Object();
    private long nextDirectoryRequestNanos = System.nanoTime();
    private final Map<String, DepartmentTreeSnapshot> departmentTrees = new ConcurrentHashMap<>();
    /** 被限流时的最大重试次数 */
    private static final int MAX_RETRIES = 3;
    /** 被限流后的初始等待时间（毫秒），指数退避 */
    private static final long RATE_LIMIT_BASE_WAIT_MS = 1000;

    // ---------- Token 缓存 ----------
    /** 简单的内存缓存：accessToken，key = appKey */
    private final Map<String, TokenCache> tokenCache = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public Integer getSocialType() {
        return SocialTypeEnum.DINGTALK.getType();
    }

    @Override
    public boolean validate(SocialClientDO client) {
        try {
            String token = getAccessToken(client);
            return StrUtil.isNotBlank(token);
        } catch (Exception e) {
            log.warn("[DingTalk][validate] 验证失败: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public List<ThirdPartyDeptDTO> fetchDepartments(SocialClientDO client) {
        return fetchDepartmentsWithResult(client).departments();
    }

    /** 拉取部门并记录结果是否完整，便于排查通讯录同步异常。 */
    public DepartmentFetchResult fetchDepartmentsWithResult(SocialClientDO client) {
        if (!shouldSyncCurrentTenant()) return new DepartmentFetchResult(List.of(), false, Set.of());
        return selectDepartments(fetchDepartmentTree(client));
    }

    public Map<Long, TenantDirectory> collectTenantDirectories(SocialClientDO client, List<Long> tenantIds) {
        DepartmentTreeSnapshot tree = fetchDepartmentTree(client);
        Map<String, Optional<ThirdPartyUserDTO>> userDetails = new HashMap<>();
        Map<Long, TenantDirectory> directories = new LinkedHashMap<>();
        for (Long tenantId : tenantIds) {
            TenantUtils.execute(tenantId, () -> {
                DepartmentFetchResult departments = selectDepartments(tree);
                UserFetchResult users = new UserFetchResult(List.of(), departments.complete());
                if (!departments.departments().isEmpty()) {
                    try {
                        users = fetchUsersWithResult(client, departments.departments(), departments.otherDeptIds(), userDetails);
                    } catch (RuntimeException ex) {
                        log.error("[DingTalk][fetchUsers] 租户 {} 人员采集异常，本轮跳过人员同步", tenantId, ex);
                        users = new UserFetchResult(List.of(), false);
                    }
                }
                directories.put(tenantId, new TenantDirectory(departments, users));
            });
        }
        return directories;
    }

    private DepartmentTreeSnapshot fetchDepartmentTree(SocialClientDO client) {
        return departmentTrees.compute(client.getClientId(), (appKey, existing) -> {
            if (existing != null && System.currentTimeMillis() < existing.reuseUntil()) {
                return existing;
            }
            String token = getAccessToken(client);
            List<ThirdPartyDeptDTO> departments = new ArrayList<>();
            boolean complete = token != null && fetchDeptTree(token, 1L, departments);
            if (!complete) {
                log.error("[DingTalk][fetchDepartments] 部门树拉取不完整（已拉取 {} 个部门），本轮跳过同步，请检查钉钉接口限流/网络/通讯录权限",
                        departments.size());
            }
            long reuseMs = complete ? DEPARTMENT_TREE_REUSE_MS : DEPARTMENT_FAILURE_REUSE_MS;
            return new DepartmentTreeSnapshot(List.copyOf(departments), complete,
                    System.currentTimeMillis() + reuseMs);
        });
    }

    private DepartmentFetchResult selectDepartments(DepartmentTreeSnapshot snapshot) {
        List<ThirdPartyDeptDTO> result = snapshot.departments();
        boolean complete = snapshot.complete();
        log.info("[DingTalk][fetchDepartments] 共拉取 {} 个部门，完整性={}", result.size(), complete);
        if (!complete) {
            return new DepartmentFetchResult(List.of(), false, Set.of());
        }

        if (!tenantEnabled) return new DepartmentFetchResult(result, true, Set.of());

        Set<String> ningbo = expandDepartments(result, NINGBO_DEPT_ROOTS);
        Set<String> shanghai = expandDepartments(result, SHANGHAI_DEPT_ROOTS);
        if (!java.util.Collections.disjoint(ningbo, shanghai)) {
            throw new IllegalStateException("宁波与上海的钉钉部门范围重叠");
        }
        boolean ningboTenant = TenantContextHolder.getRequiredTenantId() == NINGBO_TENANT_ID;
        // 未分配的部门归宁波；判断双地归属时只使用双方明确配置的分支。
        return new DepartmentFetchResult(result.stream()
                .filter(dept -> ningboTenant != shanghai.contains(dept.getSourceDeptId())).toList(),
                true, ningboTenant ? shanghai : ningbo);
    }

    static Set<String> expandDepartments(List<ThirdPartyDeptDTO> departments, Set<String> roots) {
        Set<String> selected = new HashSet<>();
        for (ThirdPartyDeptDTO dept : departments) {
            if (roots.contains(dept.getSourceDeptId()) || selected.contains(dept.getSourceParentId())) {
                selected.add(dept.getSourceDeptId());
            }
        }
        if (!selected.containsAll(roots)) {
            throw new IllegalStateException("钉钉部门树缺少配置的同步部门");
        }
        return selected;
    }

    @Override
    public List<ThirdPartyUserDTO> fetchUsers(SocialClientDO client) {
        // 兜底：无 dept 列表时自行拉取
        var scope = fetchDepartmentsWithResult(client);
        return fetchUsersWithResult(client, scope.departments(), scope.otherDeptIds()).users();
    }

    /**
     * 拉取用户（传入已拉取好的部门列表，避免重复调用）
     */
    public List<ThirdPartyUserDTO> fetchUsers(SocialClientDO client, List<ThirdPartyDeptDTO> depts) {
        if (tenantEnabled) return fetchUsers(client);
        return fetchUsersWithResult(client, depts, Set.of()).users();
    }

    /**
     * 拉取用户并记录结果是否完整，接口失败时保留已拉取的数据及异常日志。
     */
    public UserFetchResult fetchUsersWithResult(SocialClientDO client, List<ThirdPartyDeptDTO> depts, Set<String> otherDeptIds) {
        return fetchUsersWithResult(client, depts, otherDeptIds, new HashMap<>());
    }

    private UserFetchResult fetchUsersWithResult(SocialClientDO client, List<ThirdPartyDeptDTO> depts,
                                                Set<String> otherDeptIds,
                                                Map<String, Optional<ThirdPartyUserDTO>> userDetails) {
        if (CollUtil.isEmpty(depts)) {
            log.warn("[DingTalk][fetchUsers] 部门列表为空，跳过用户拉取");
            return new UserFetchResult(List.of(), false);
        }
        String token = getAccessToken(client);
        List<ThirdPartyUserDTO> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        boolean complete = true;

        int deptIdx = 0;
        for (ThirdPartyDeptDTO dept : depts) {
            deptIdx++;
            if (deptIdx % 10 == 0) {
                log.info("[DingTalk][fetchUsers] 进度: {}/{} 个部门, 已收集 {} 个用户",
                        deptIdx, depts.size(), result.size());
            }
            if (!fetchUsersByDept(token, Long.parseLong(dept.getSourceDeptId()), result, seen, otherDeptIds, userDetails)) {
                complete = false;
            }
        }
        // 根部门也可能直接挂载用户；放在子部门之后，避免覆盖已有的具体部门归属。
        boolean includeRoot = !tenantEnabled || TenantContextHolder.getRequiredTenantId() == NINGBO_TENANT_ID;
        if (includeRoot && !fetchUsersByDept(token, 1L, result, seen, otherDeptIds, userDetails)) {
            complete = false;
        }

        log.info("[DingTalk][fetchUsers] 共拉取 {} 个用户，完整性={}", result.size(), complete);
        if (!complete) {
            log.error("[DingTalk][fetchUsers] 用户拉取不完整（已拉取 {} 个用户，覆盖 {} 个部门），本轮结果可能缺少部分人员",
                    result.size(), depts.size());
        }
        return new UserFetchResult(result, complete);
    }

    // ==================== Token 管理 ====================

    private String getAccessToken(SocialClientDO client) {
        String appKey = client.getClientId();

        // 检查缓存
        TokenCache cache = tokenCache.get(appKey);
        if (cache != null && System.currentTimeMillis() < cache.expireTime) {
            return cache.token;
        }

        // 请求新 token（新版 OAuth2 API，token 携带 scope 信息）
        Map<String, String> body = Map.of("appKey", appKey, "appSecret", client.getClientSecret());
        HttpResponse resp = HttpRequest.post(GET_TOKEN_URL)
                .body(JsonUtils.toJsonString(body))
                .execute();
        JsonNode json = JsonUtils.parseObject(resp.body(), JsonNode.class);

        if (json == null || json.get("accessToken") == null) {
            log.error("[DingTalk][getAccessToken] 获取失败: {}", resp.body());
            return null;
        }

        String token = json.get("accessToken").asText();
        long expiresIn = json.get("expireIn").asLong(7200);
        log.info("[DingTalk][getAccessToken] 获取成功");
        tokenCache.put(appKey, new TokenCache(token, System.currentTimeMillis() + expiresIn * 1000 - 60_000));
        return token;
    }

    // ==================== 部门 ====================

    /**
     * 递归拉取部门树：使用 listsub 接口，一次调用返回子部门的完整信息
     * （dept_id、name、parent_id、order），无需再逐个调用 get 接口，
     * 彻底解决 N+1 调用导致的 QPS 限流问题。
     */
    private boolean fetchDeptTree(String token, Long deptId, List<ThirdPartyDeptDTO> result) {
        DepartmentChildrenFetchResult fetchResult = fetchSubDepts(token, deptId);
        if (!fetchResult.complete()) {
            return false;
        }
        List<ThirdPartyDeptDTO> children = fetchResult.departments();
        if (CollUtil.isEmpty(children)) return true;

        for (ThirdPartyDeptDTO child : children) {
            result.add(child);
            // 递归拉子部门
            if (!fetchDeptTree(token, Long.parseLong(child.getSourceDeptId()), result)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 调用 listsub 接口，一次获取指定部门下的所有子部门（含完整信息）
     */
    private DepartmentChildrenFetchResult fetchSubDepts(String token, Long deptId) {
        JsonNode json = requestDirectory(DEPT_LISTSUB_URL, token, Map.of("dept_id", deptId));
        DepartmentChildrenFetchResult result = directoryRequestSucceeded(json)
                ? parseSubDepts(json.get("result")) : new DepartmentChildrenFetchResult(List.of(), false);
        if (!result.complete()) {
            log.warn("[DingTalk][fetchSubDepts] deptId={} 子部门拉取失败或响应缺少有效 result", deptId);
        }
        return result;
    }

    private boolean directoryRequestSucceeded(JsonNode json) {
        return json != null && json.path("errcode").asInt(-1) == 0;
    }

    private JsonNode requestDirectory(String endpoint, String token, Map<String, ?> body) {
        if (token == null) {
            return null;
        }
        synchronized (directoryRequestLock) {
            for (int retry = 0; retry <= MAX_RETRIES; retry++) {
                long waitNanos = nextDirectoryRequestNanos - System.nanoTime();
                if (waitNanos > 0) {
                    safeSleep(TimeUnit.NANOSECONDS.toMillis(waitNanos - 1) + 1);
                }
                if (Thread.currentThread().isInterrupted()) {
                    return null;
                }
                nextDirectoryRequestNanos = System.nanoTime()
                        + TimeUnit.MILLISECONDS.toNanos(DIRECTORY_REQUEST_INTERVAL_MS);
                try (HttpResponse response = HttpRequest.post(endpoint + "?access_token=" + token)
                        .contentType("application/json").timeout(DIRECTORY_TIMEOUT_MS)
                        .body(JsonUtils.toJsonString(body)).execute()) {
                    int status = response.getStatus();
                    JsonNode json = status == 429 ? null : JsonUtils.parseObject(response.body(), JsonNode.class);
                    int code = json == null ? -1 : json.path("errcode").asInt(-1);
                    if (status == 200 && code == 0) {
                        return json;
                    }
                    String subCode = json == null ? "" : json.path("sub_code").asText();
                    log.warn("[DingTalk] 通讯录接口调用失败: endpoint={}, HTTP={}, errcode={}, sub_code={}, attempt={}/{}",
                            endpoint, status, code, subCode, retry + 1, MAX_RETRIES + 1);
                    if (status != 429 && code != 88) {
                        return status == 200 ? json : null;
                    }
                    nextDirectoryRequestNanos = System.nanoTime() + TimeUnit.MILLISECONDS
                            .toNanos(RATE_LIMIT_BASE_WAIT_MS * (1L << retry));
                }
            }
            return null;
        }
    }
    private DepartmentChildrenFetchResult parseSubDepts(JsonNode deptArray) {
        if (deptArray == null || !deptArray.isArray()) {
            return new DepartmentChildrenFetchResult(List.of(), false);
        }

        List<ThirdPartyDeptDTO> list = new ArrayList<>();
        for (JsonNode dept : deptArray) {
            ThirdPartyDeptDTO dto = new ThirdPartyDeptDTO();
            dto.setSourceDeptId(String.valueOf(dept.get("dept_id").asLong()));
            dto.setSourceParentId(String.valueOf(dept.get("parent_id").asLong()));
            dto.setName(dept.get("name").asText());
            dto.setSort(dept.has("order") ? dept.get("order").asInt() : 0);
            list.add(dto);
        }
        return new DepartmentChildrenFetchResult(list, true);
    }

    // ==================== 用户 ====================

    private boolean fetchUsersByDept(String token, Long deptId,
                                     List<ThirdPartyUserDTO> result, Set<String> seenUserIds, Set<String> otherDeptIds,
                                     Map<String, Optional<ThirdPartyUserDTO>> userDetails) {
        int cursor = 0;
        int size = 100;

        while (true) {
            Map<String, Object> body = new java.util.HashMap<>();
            body.put("dept_id", deptId);
            body.put("cursor", cursor);
            body.put("size", size);

            JsonNode json = requestDirectory(USER_LIST_URL, token, body);
            if (!directoryRequestSucceeded(json)) {
                log.warn("[DingTalk][fetchUsersByDept] deptId={} 拉取失败", deptId);
                return false;
            }

            JsonNode resultNode = json.get("result");
            if (resultNode == null || !resultNode.has("list")) return false;

            JsonNode userList = resultNode.get("list");
            if (userList == null || !userList.isArray() || userList.size() == 0) break;

            for (JsonNode user : userList) {
                String userId = user.get("userid").asText();
                if (!seenUserIds.add(userId)) continue; // 去重

                // 拉取用户详情（含手机号、unionid）
                ThirdPartyUserDTO dto = userDetails.computeIfAbsent(userId,
                        id -> Optional.ofNullable(fetchUserDetail(token, id))).orElse(null);
                if (dto != null) {
                    if (tenantEnabled && (!dto.getDeptIds().contains(String.valueOf(deptId))
                            || dto.getDeptIds().stream().anyMatch(otherDeptIds::contains))) {
                        log.warn("[DingTalk] 用户部门归属不明确，跳过同步: userId={}", userId);
                        continue;
                    }
                    // 补充部门信息
                    ThirdPartyUserDTO scopedUser = BeanUtils.toBean(dto, ThirdPartyUserDTO.class);
                    scopedUser.setDeptIds(List.of(String.valueOf(deptId)));
                    result.add(scopedUser);
                } else {
                    return false;
                }
            }

            // 翻页
            if (!resultNode.has("has_more") || !resultNode.get("has_more").asBoolean()) break;
            cursor = resultNode.get("next_cursor").asInt();
        }
        return true;
    }

    public boolean isUserNotFound(SocialClientDO client, String userId) {
        return isUserNotFound(client, USER_DETAIL_URL, Map.of("userid", userId));
    }

    public boolean isUserNotFoundByMobile(SocialClientDO client, String mobile) {
        return isUserNotFound(client, "https://oapi.dingtalk.com/topapi/v2/user/getbymobile", Map.of("mobile", mobile));
    }

    private boolean isUserNotFound(SocialClientDO client, String url, Map<String, String> params) {
        try {
            JsonNode result = requestDirectory(url, getAccessToken(client), params);
            return result != null && result.path("errcode").asInt(-1) == 60121;
        } catch (Exception ex) {
            log.warn("[DingTalk] 缺失成员复查异常，保留账号状态: {}", ex.getClass().getSimpleName());
        }
        return false;
    }

    private ThirdPartyUserDTO fetchUserDetail(String token, String userId) {
        JsonNode json = requestDirectory(USER_DETAIL_URL, token, Map.of("userid", userId));
        if (!directoryRequestSucceeded(json)) {
            log.warn("[DingTalk][fetchUserDetail] userId={} 拉取失败", userId);
            return null;
        }
        JsonNode result = json.get("result");
        ThirdPartyUserDTO dto = new ThirdPartyUserDTO();
        dto.setSourceUserId(result.get("userid").asText());
        dto.setOpenid(result.has("unionid") ? result.get("unionid").asText() : result.get("userid").asText());
        dto.setNickname(result.get("name").asText());
        dto.setAvatar(result.has("avatar") ? result.get("avatar").asText() : null);
        dto.setMobile(result.has("mobile") ? result.get("mobile").asText() : null);
        dto.setEmail(result.has("email") ? result.get("email").asText() : null);
        dto.setEmployeeNo(result.hasNonNull("job_number") ? result.get("job_number").asText() : null);
        List<String> departmentIds = new ArrayList<>();
        result.path("dept_id_list").forEach(dept -> departmentIds.add(dept.asText()));
        dto.setDeptIds(departmentIds);
        return dto;
    }

    /**
     * 等待请求间隔，并保留线程中断状态。
     */
    private void safeSleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[DingTalk][safeSleep] 线程被中断");
        }
    }

    // ==================== 内部类 ====================

    private record DepartmentTreeSnapshot(List<ThirdPartyDeptDTO> departments, boolean complete, long reuseUntil) {}

    private record TokenCache(String token, long expireTime) {}

    public record DepartmentFetchResult(List<ThirdPartyDeptDTO> departments, boolean complete, Set<String> otherDeptIds) {}

    private record DepartmentChildrenFetchResult(List<ThirdPartyDeptDTO> departments, boolean complete) {}

    public record UserFetchResult(List<ThirdPartyUserDTO> users, boolean complete) {}

    public record TenantDirectory(DepartmentFetchResult departments, UserFetchResult users) {}

}
