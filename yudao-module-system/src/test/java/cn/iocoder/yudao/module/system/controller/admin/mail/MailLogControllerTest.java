package cn.iocoder.yudao.module.system.controller.admin.mail;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.system.controller.admin.mail.vo.log.MailLogPageReqVO;
import cn.iocoder.yudao.module.system.controller.admin.mail.vo.log.MailLogRespVO;
import cn.iocoder.yudao.module.system.dal.dataobject.mail.MailLogDO;
import cn.iocoder.yudao.module.system.dal.dataobject.user.AdminUserDO;
import cn.iocoder.yudao.module.system.service.mail.MailLogService;
import cn.iocoder.yudao.module.system.service.user.AdminUserService;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MailLogControllerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private MailLogController controller;
    @Mock
    private MailLogService mailLogService;
    @Mock
    private AdminUserService userService;

    private final AdminUserDO user = AdminUserDO.builder().id(705L).nickname("张三").employeeNo("0012").build();

    @Test
    void pageResolvesOnlyAdminRecipientsInOneBatch() {
        MailLogPageReqVO query = new MailLogPageReqVO();
        List<MailLogDO> logs = List.of(
                recipient(UserTypeEnum.ADMIN, 705L), recipient(UserTypeEnum.ADMIN, 705L),
                recipient(UserTypeEnum.MEMBER, 705L), recipient(UserTypeEnum.MEMBER, 706L),
                recipient(UserTypeEnum.ADMIN, 770L), new MailLogDO());
        when(mailLogService.getMailLogPage(query)).thenReturn(new PageResult<>(logs, 15L));
        when(userService.getUserMap(Set.of(705L, 770L))).thenReturn(Map.of(705L, user));

        PageResult<MailLogRespVO> page = controller.getMailLogPage(query).getData();

        verify(userService).getUserMap(Set.of(705L, 770L));
        assertEquals(15L, page.getTotal());
        assertEquals(logs.size(), page.getList().size());
        for (int i = 0; i < logs.size(); i++) {
            MailLogRespVO row = page.getList().get(i);
            assertEquals(logs.get(i).getUserId(), row.getUserId());
            assertEquals(i < 2 ? "张三" : null, row.getUserNickname());
            assertEquals(i < 2 ? "0012" : null, row.getEmployeeNo());
        }
    }

    @Test
    void detailPreservesEmployeeNumberAndHandlesMissingLog() {
        when(mailLogService.getMailLog(80L)).thenReturn(recipient(UserTypeEnum.ADMIN, 705L));
        when(userService.getUserMap(Set.of(705L))).thenReturn(Map.of(705L, user));

        MailLogRespVO detail = controller.getMailLog(80L).getData();

        assertEquals("张三", detail.getUserNickname());
        assertEquals("0012", detail.getEmployeeNo());
        assertNull(controller.getMailLog(81L).getData());
    }

    private static MailLogDO recipient(UserTypeEnum type, Long id) {
        return MailLogDO.builder().userType(type.getValue()).userId(id).build();
    }

}
