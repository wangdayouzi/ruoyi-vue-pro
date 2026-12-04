package cn.iocoder.yudao.module.reagent.service.securedisk;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SecureDiskOtherPathTest {

    @Test
    void acceptsCompleteUncPaths() {
        assertEquals("\\\\nas\\Study", SecureDiskFormService.normalizeUnc("\\\\nas\\Study\\"));
        assertEquals("\\\\another-nas\\Archive\\Run 1",
                SecureDiskFormService.normalizeUnc("\\\\another-nas\\Archive\\Run 1"));
    }

    @Test
    void rejectsIncompleteOrInvalidUncPaths() {
        String root = "\\\\nas\\Study";
        assertThrows(ServiceException.class, () -> SecureDiskFormService.normalizeUnc(root + "\\......\\Target"));
        assertThrows(ServiceException.class, () -> SecureDiskFormService.normalizeUnc(root + "\\..\\Admin"));
        assertThrows(ServiceException.class, () -> SecureDiskFormService.normalizeUnc(root + "\\.. \\Admin"));
        assertThrows(ServiceException.class, () -> SecureDiskFormService.normalizeUnc("\\\\"));
        assertThrows(ServiceException.class, () -> SecureDiskFormService.normalizeUnc("\\\\nas"));
    }
}
