package cn.iocoder.yudao.module.reagent.service.securedisk;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SecureDiskParticipantAccountsTest {

    @Test
    void preservesTypedAccountNamesAndTheirOrder() {
        assertEquals(List.of("LAB\\J.Smith", "张三", "Case_Sensitive01"),
                SecureDiskFormService.parseParticipantAccounts(" LAB\\J.Smith，张三、Case_Sensitive01 "));
    }

    @Test
    void rejectsBlankOrMultilineEntries() {
        assertThrows(ServiceException.class, () -> SecureDiskFormService.parseParticipantAccounts("， 、"));
        assertThrows(ServiceException.class, () -> SecureDiskFormService.parseParticipantAccounts("name\nother"));
    }
}
