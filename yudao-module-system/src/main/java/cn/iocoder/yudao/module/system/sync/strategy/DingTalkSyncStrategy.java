package cn.iocoder.yudao.module.system.sync.strategy;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.system.dal.dataobject.social.SocialClientDO;
import cn.iocoder.yudao.module.system.enums.social.SocialTypeEnum;
import cn.iocoder.yudao.module.system.sync.dto.ThirdPartyDeptDTO;
import cn.iocoder.yudao.module.system.sync.dto.ThirdPartyUserDTO;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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

    private static final long NINGBO_TENANT_ID = 124L;
    private static final long SHANGHAI_TENANT_ID = 123L;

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
    /** 用户详情接口调用间隔（毫秒），避免短时间大量请求触发限流 */
    private static final long USER_DETAIL_DELAY_MS = 200;
    private static final long DEPT_LIST_DELAY_MS = 100;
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
        String token = getAccessToken(client);
        List<ThirdPartyDeptDTO> result = new ArrayList<>();
        // 从根部门(1)开始递归拉取
        boolean complete = fetchDeptTree(token, 1L, result);
        log.info("[DingTalk][fetchDepartments] 共拉取 {} 个部门，完整性={}", result.size(), complete);
        if (!tenantEnabled) return new DepartmentFetchResult(result, complete, Set.of());
        if (!complete) {
            // 部门树不完整时无法保证上海/宁波的切分正确，本轮直接跳过；这里用 error 明确记录，避免只留一条 info
            log.error("[DingTalk][fetchDepartments] 部门树拉取不完整（已拉取 {} 个部门），本轮跳过同步，请检查钉钉接口限流/网络/通讯录权限",
                    result.size());
            return new DepartmentFetchResult(List.of(), false, Set.of());
        }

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
            if (!fetchUsersByDept(token, Long.parseLong(dept.getSourceDeptId()), result, seen, otherDeptIds)) {
                complete = false;
            }
        }
        // 根部门也可能直接挂载用户；放在子部门之后，避免覆盖已有的具体部门归属。
        boolean includeRoot = !tenantEnabled || TenantContextHolder.getRequiredTenantId() == NINGBO_TENANT_ID;
        if (includeRoot && !fetchUsersByDept(token, 1L, result, seen, otherDeptIds)) {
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

        boolean complete = true;
        for (ThirdPartyDeptDTO child : children) {
            result.add(child);
            // 递归拉子部门
            if (!fetchDeptTree(token, Long.parseLong(child.getSourceDeptId()), result)) {
                complete = false;
            }
        }
        return complete;
    }

    /**
     * 调用 listsub 接口，一次获取指定部门下的所有子部门（含完整信息）
     */
    private DepartmentChildrenFetchResult fetchSubDepts(String token, Long deptId) {
        String url = DEPT_LISTSUB_URL + "?access_token=" + token;
        for (int retry = 0; retry <= MAX_RETRIES; retry++) {
            safeSleep(DEPT_LIST_DELAY_MS);
            if (Thread.currentThread().isInterrupted()) {
                return new DepartmentChildrenFetchResult(List.of(), false);
            }
            try (HttpResponse response = HttpRequest.post(url)
                    .body(JsonUtils.toJsonString(Map.of("dept_id", deptId))).execute()) {
                int status = response.getStatus();
                JsonNode json = status == 429 ? null : JsonUtils.parseObject(response.body(), JsonNode.class);
                int code = json == null ? -1 : json.path("errcode").asInt(-1);
                if (status == 200 && code == 0) {
                    return parseSubDepts(json.get("result"));
                }
                if ((status != 429 && (code != 88 || !"90018".equals(json.path("sub_code").asText())))
                        || retry == MAX_RETRIES) {
                    log.warn("[DingTalk][fetchSubDepts] deptId={} 拉取失败: HTTP={}, errcode={}", deptId, status, code);
                    return new DepartmentChildrenFetchResult(List.of(), false);
                }
                log.warn("[DingTalk][fetchSubDepts] deptId={} 触发限流，退避后重试 {}/{}",
                        deptId, retry + 1, MAX_RETRIES);
            }
            sleepBeforeRetry(retry);
        }
        return new DepartmentChildrenFetchResult(List.of(), false);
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
                                     List<ThirdPartyUserDTO> result, Set<String> seenUserIds, Set<String> otherDeptIds) {
        int cursor = 0;
        int size = 100;

        while (true) {
            String url = USER_LIST_URL + "?access_token=" + token;
            Map<String, Object> body = new java.util.HashMap<>();
            body.put("dept_id", deptId);
            body.put("cursor", cursor);
            body.put("size", size);

            HttpResponse resp = HttpRequest.post(url)
                    .body(JsonUtils.toJsonString(body))
                    .execute();
            JsonNode json = JsonUtils.parseObject(resp.body(), JsonNode.class);
            if (json == null || json.get("errcode").asInt() != 0) {
                log.warn("[DingTalk][fetchUsersByDept] deptId={} 拉取失败: {}", deptId, resp.body());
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
                ThirdPartyUserDTO dto = fetchUserDetail(token, userId);
                if (dto != null) {
                    if (tenantEnabled && (!dto.getDeptIds().contains(String.valueOf(deptId))
                            || dto.getDeptIds().stream().anyMatch(otherDeptIds::contains))) {
                        log.warn("[DingTalk] 用户部门归属不明确，跳过同步: userId={}", userId);
                        continue;
                    }
                    // 补充部门信息
                    List<String> deptIds = new ArrayList<>();
                    deptIds.add(String.valueOf(deptId));
                    dto.setDeptIds(deptIds);
                    result.add(dto);
                } else {
                    return false;
                }
                // QPS 控制：每次用户详情调用后等待
                safeSleep(USER_DETAIL_DELAY_MS);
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
        try (HttpResponse response = HttpRequest.post(url + "?access_token=" + getAccessToken(client))
                .contentType("application/json").timeout(10000)
                .body(JsonUtils.toJsonString(params)).execute()) {
            JsonNode result = JsonUtils.parseObject(response.body(), JsonNode.class);
            int code = result == null ? -1 : result.path("errcode").asInt(-1);
            if (response.getStatus() == 200 && code == 60121) {
                return true;
            }
            if (response.getStatus() != 200 || code != 0) {
                log.warn("[DingTalk] 缺失成员复查失败，保留账号状态: HTTP={}, errcode={}", response.getStatus(), code);
            }
        } catch (Exception ex) {
            log.warn("[DingTalk] 缺失成员复查异常，保留账号状态: {}", ex.getClass().getSimpleName());
        }
        return false;
    }

    private ThirdPartyUserDTO fetchUserDetail(String token, String userId) {
        for (int retry = 0; retry < MAX_RETRIES; retry++) {
            String url = USER_DETAIL_URL + "?access_token=" + token;
            Map<String, Object> body = Map.of("userid", userId);

            HttpResponse resp = HttpRequest.post(url)
                    .body(JsonUtils.toJsonString(body))
                    .execute();
            JsonNode json = JsonUtils.parseObject(resp.body(), JsonNode.class);
            if (json == null) {
                log.warn("[DingTalk][fetchUserDetail] userId={} 响应为空，重试 {}/{}", userId, retry + 1, MAX_RETRIES);
                sleepBeforeRetry(retry);
                continue;
            }
            int errcode = json.get("errcode").asInt();
            if (errcode == 0) {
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
            // errcode=88 表示 QPS 限流，需要退避重试
            if (errcode == 88) {
                JsonNode subCode = json.get("sub_code");
                log.warn("[DingTalk][fetchUserDetail] userId={} QPS限流(sub_code={}), 重试 {}/{}",
                        userId, subCode != null ? subCode.asText() : "N/A", retry + 1, MAX_RETRIES);
                sleepBeforeRetry(retry);
                continue;
            }
            log.warn("[DingTalk][fetchUserDetail] userId={} 拉取失败: {}", userId, resp.body());
            return null;
        }
        log.error("[DingTalk][fetchUserDetail] userId={} 重试{}次后仍失败", userId, MAX_RETRIES);
        return null;
    }

    // ==================== 限流与重试工具方法 ====================

    /**
     * 被限流后的指数退避等待
     * @param retry 当前重试次数（0-based）
     */
    private void sleepBeforeRetry(int retry) {
        long waitMs = RATE_LIMIT_BASE_WAIT_MS * (1L << retry); // 1s, 2s, 4s
        safeSleep(waitMs);
    }

    /**
     * 安全的 sleep，忽略中断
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

    private record TokenCache(String token, long expireTime) {}

    public record DepartmentFetchResult(List<ThirdPartyDeptDTO> departments, boolean complete, Set<String> otherDeptIds) {}

    private record DepartmentChildrenFetchResult(List<ThirdPartyDeptDTO> departments, boolean complete) {}

    public record UserFetchResult(List<ThirdPartyUserDTO> users, boolean complete) {}

}
