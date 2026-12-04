package cn.iocoder.yudao.module.system.sync.strategy;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import cn.iocoder.yudao.module.system.dal.dataobject.social.SocialClientDO;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
