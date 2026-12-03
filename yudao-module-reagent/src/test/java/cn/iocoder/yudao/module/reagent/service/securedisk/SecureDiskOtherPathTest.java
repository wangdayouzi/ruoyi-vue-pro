package cn.iocoder.yudao.module.reagent.service.securedisk;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SecureDiskOtherPathTest {

    private static final String ROOT = "\\\\nas\\Study";

    @Test
    void acceptsOnlyTheSelectedRootAndItsDescendants() {
        assertEquals(ROOT, SecureDiskFormService.otherPath(ROOT, ROOT + "\\"));
        assertEquals("\\\\NAS\\study\\Run 1", SecureDiskFormService.otherPath(ROOT, "\\\\NAS\\study\\Run 1"));
        assertThrows(ServiceException.class, () -> SecureDiskFormService.otherPath(ROOT, ROOT + "Archive"));
        assertThrows(ServiceException.class, () -> SecureDiskFormService.otherPath(ROOT, ROOT + "\\..\\Admin"));
        assertThrows(ServiceException.class, () -> SecureDiskFormService.otherPath(ROOT, ROOT + "\\.. \\Admin"));
        assertThrows(ServiceException.class, () -> SecureDiskFormService.otherPath(ROOT, "\\\\"));
    }
}
