package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.quality.service.review.QualityResponderService;
import cn.iocoder.yudao.module.system.api.permission.PermissionApi;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QualityResponderServiceTest {

    private final PermissionApi permissions = mock(PermissionApi.class);
    private final QualityResponderService service = new QualityResponderService(permissions);
    private static final Set<String> REQUIRED = Set.of("quality:reply:query", "quality:reply:submit");

    @Test
    void dropdownAndAssignmentRequireBothPermissions() {
        when(permissions.getEnabledUserIdsWithAllPermissions(null, REQUIRED)).thenReturn(Set.of(8L, 4L));
        assertEquals(List.of(4L, 8L), service.responderIds());

        // 打开下拉后 8 号人员失去权限，提交时重新校验整份名单。
        var selected = List.of(4L, 8L);
        when(permissions.getEnabledUserIdsWithAllPermissions(selected, REQUIRED)).thenReturn(Set.of(4L));
        assertThrows(ServiceException.class, () -> service.validate(selected));
        when(permissions.getEnabledUserIdsWithAllPermissions(List.of(4L), REQUIRED)).thenReturn(Set.of(4L));
        assertDoesNotThrow(() -> service.validate(List.of(4L)));
    }

    @Test
    void emptyAssignmentDoesNotResolveEntireDirectory() {
        assertThrows(ServiceException.class, () -> service.validate(List.of()));
        assertTrue(service.eligibleIds(null).isEmpty());
        assertTrue(service.eligibleIds(List.of()).isEmpty());
        verifyNoInteractions(permissions);
    }
}
