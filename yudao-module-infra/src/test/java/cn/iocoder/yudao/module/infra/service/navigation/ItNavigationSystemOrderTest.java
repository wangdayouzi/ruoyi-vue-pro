package cn.iocoder.yudao.module.infra.service.navigation;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.infra.service.navigation.ItNavigationService.SystemOrder;
import cn.iocoder.yudao.module.infra.service.navigation.ItNavigationService.SystemOrderItem;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.sql.ResultSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ItNavigationSystemOrderTest {

    @Test
    void savesCompleteCategoryInSubmittedOrder() throws Exception {
        JdbcTemplate jdbc = mockCatalog();
        new ItNavigationService(jdbc).reorderSystems(7L,
                new SystemOrder(List.of(new SystemOrderItem(12L, 4), new SystemOrderItem(11L, 2))));

        InOrder calls = inOrder(jdbc);
        calls.verify(jdbc).execute(startsWith("LOCK TABLE"));
        calls.verify(jdbc).update(contains("version = version + 1"), eq(7L), eq(10), anyString(),
                eq(12L), eq(7L), eq(10));
        calls.verify(jdbc).update(contains("version = version + 1"), eq(7L), eq(20), anyString(),
                eq(11L), eq(7L), eq(20));
    }

    @Test
    void rejectsIncompleteDuplicateOrStaleOrdersBeforeWriting() throws Exception {
        JdbcTemplate jdbc = mockCatalog();
        ItNavigationService service = new ItNavigationService(jdbc);
        for (List<SystemOrderItem> invalid : List.of(
                List.of(new SystemOrderItem(11L, 2)),
                List.of(new SystemOrderItem(11L, 2), new SystemOrderItem(11L, 2)),
                List.of(new SystemOrderItem(11L, 2), new SystemOrderItem(12L, 3)))) {
            assertThrows(ServiceException.class, () -> service.reorderSystems(7L, new SystemOrder(invalid)));
        }
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    private JdbcTemplate mockCatalog() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet result = mock(ResultSet.class);
        when(result.getLong("id")).thenReturn(11L, 12L);
        when(result.getInt("version")).thenReturn(2, 4);
        doAnswer(invocation -> {
            // Reset the result to the same snapshot for each submitted order.
            when(result.getLong("id")).thenReturn(11L, 12L);
            when(result.getInt("version")).thenReturn(2, 4);
            RowCallbackHandler handler = invocation.getArgument(1);
            handler.processRow(result);
            handler.processRow(result);
            return null;
        }).when(jdbc).query(contains("SELECT id, version"), any(RowCallbackHandler.class), eq(7L));
        return jdbc;
    }
}
