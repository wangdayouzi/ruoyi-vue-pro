package cn.iocoder.yudao.module.system.sync.strategy;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import com.fasterxml.jackson.databind.JsonNode;
import cn.iocoder.yudao.module.system.dal.dataobject.social.SocialClientDO;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class DingTalkSyncStrategyTest {

    @Test
    void concurrentCallsForSameAppReuseOneDepartmentTree() throws Exception {
        var strategy = new DingTalkSyncStrategy();
        var directoryCalls = new AtomicInteger();
        var barrier = new CyclicBarrier(2);
        Callable<Boolean> fetch = () -> {
            try (var http = mockStatic(HttpRequest.class)) {
                http.when(() -> HttpRequest.post(anyString())).thenAnswer(invocation -> {
                    String url = invocation.getArgument(0);
                    if (url.endsWith("/accessToken")) {
                        return request("{\"accessToken\":\"test-token\",\"expireIn\":7200}");
                    }
                    directoryCalls.incrementAndGet();
                    return request("{\"errcode\":0,\"result\":[]}");
                });
                barrier.await(5, TimeUnit.SECONDS);
                return strategy.fetchDepartmentsWithResult(client()).complete();
            }
        };
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(fetch);
            var second = executor.submit(fetch);
            assertTrue(first.get(10, TimeUnit.SECONDS));
            assertTrue(second.get(10, TimeUnit.SECONDS));
            assertEquals(1, directoryCalls.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void retriesRateLimitWithoutSubCodeAndRejectsIncompleteTree() {
        var strategy = new DingTalkSyncStrategy();
        var directoryCalls = new AtomicInteger();
        try (var http = mockStatic(HttpRequest.class)) {
            http.when(() -> HttpRequest.post(anyString())).thenAnswer(invocation -> {
                String url = invocation.getArgument(0);
                if (url.endsWith("/accessToken")) {
                    return request("{\"accessToken\":\"test-token\",\"expireIn\":7200}");
                }
                return request(directoryCalls.incrementAndGet() == 1
                        ? "{\"errcode\":88}" : "{\"errcode\":60011}");
            });
            var result = strategy.fetchDepartmentsWithResult(client());
            assertFalse(result.complete());
            assertTrue(result.departments().isEmpty());
            assertEquals(2, directoryCalls.get());
        }
    }

    @Test
    void oneDirectoryRunSplitsTenantsAndReusesEmployeeDetailsOnTheCallingThread() {
        var strategy = new DingTalkSyncStrategy();
        ReflectionTestUtils.setField(strategy, "tenantEnabled", true);
        Set<?> shanghaiRoots = (Set<?>) ReflectionTestUtils.getField(DingTalkSyncStrategy.class, "SHANGHAI_DEPT_ROOTS");
        Set<?> ningboRoots = (Set<?>) ReflectionTestUtils.getField(DingTalkSyncStrategy.class, "NINGBO_DEPT_ROOTS");
        String shanghaiDept = shanghaiRoots.iterator().next().toString();
        String rootResult = JsonUtils.toJsonString(Map.of("errcode", 0, "result",
                Stream.concat(shanghaiRoots.stream(), ningboRoots.stream())
                        .map(id -> Map.of("dept_id", id, "parent_id", 1, "name", "test dept")).toList()));
        Map<Long, Integer> departmentRequests = new HashMap<>();
        Map<Long, Integer> memberListRequests = new HashMap<>();
        AtomicInteger detailRequests = new AtomicInteger();

        // 静态 Mock 只在当前线程生效，也验证了采集没有派发到线程池。
        try (var http = mockStatic(HttpRequest.class)) {
            http.when(() -> HttpRequest.post(anyString())).thenAnswer(invocation -> {
                String url = invocation.getArgument(0);
                if (url.endsWith("/accessToken")) {
                    return request("{\"accessToken\":\"test-token\",\"expireIn\":7200}");
                }
                var httpRequest = mock(HttpRequest.class, RETURNS_SELF);
                when(httpRequest.body(anyString())).thenAnswer(bodyCall -> {
                    JsonNode body = JsonUtils.parseObject(bodyCall.getArgument(0, String.class), JsonNode.class);
                    long deptId = body.path("dept_id").asLong();
                    if (url.contains("/department/listsub")) {
                        departmentRequests.merge(deptId, 1, Integer::sum);
                        return request(deptId == 1 ? rootResult : "{\"errcode\":0,\"result\":[]}");
                    }
                    if (url.contains("/user/listsimple")) {
                        memberListRequests.merge(deptId, 1, Integer::sum);
                        String members = deptId == 1 || Long.toString(deptId).equals(shanghaiDept)
                                ? "[{\"userid\":\"employee\"}]" : "[]";
                        return request("{\"errcode\":0,\"result\":{\"list\":" + members + "}}");
                    }
                    detailRequests.incrementAndGet();
                    return request("{\"errcode\":0,\"result\":{\"userid\":\"employee\",\"name\":\"Test\","
                            + "\"dept_id_list\":[" + shanghaiDept + ",1]}}");
                });
                return httpRequest;
            });
            var directories = strategy.collectTenantDirectories(client(), List.of(123L, 124L));
            assertTrue(directories.get(123L).users().complete());
            assertTrue(directories.get(124L).users().complete());
            assertEquals(1, directories.get(123L).users().users().size());
            assertEquals(List.of(shanghaiDept), directories.get(123L).users().users().get(0).getDeptIds());
            assertTrue(directories.get(124L).users().users().isEmpty());
            assertEquals(shanghaiRoots.size(), directories.get(123L).departments().departments().size());
            assertEquals(ningboRoots.size(), directories.get(124L).departments().departments().size());
        }
        assertEquals(shanghaiRoots.size() + ningboRoots.size() + 1, departmentRequests.size());
        assertEquals(departmentRequests, memberListRequests);
        assertTrue(departmentRequests.values().stream().allMatch(count -> count == 1));
        assertEquals(1, detailRequests.get());
        assertNull(TenantContextHolder.getTenantId());
    }

    private static SocialClientDO client() {
        var client = new SocialClientDO();
        client.setClientId("test-app");
        client.setClientSecret("test-secret");
        return client;
    }

    private static HttpRequest request(String body) {
        var request = mock(HttpRequest.class, RETURNS_SELF);
        var response = mock(HttpResponse.class);
        when(response.getStatus()).thenReturn(200);
        when(response.body()).thenReturn(body);
        when(request.execute()).thenReturn(response);
        return request;
    }
}
