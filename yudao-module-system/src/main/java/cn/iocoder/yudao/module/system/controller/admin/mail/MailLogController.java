package cn.iocoder.yudao.module.system.controller.admin.mail;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.module.system.controller.admin.mail.vo.log.MailLogPageReqVO;
import cn.iocoder.yudao.module.system.controller.admin.mail.vo.log.MailLogRespVO;
import cn.iocoder.yudao.module.system.dal.dataobject.mail.MailLogDO;
import cn.iocoder.yudao.module.system.dal.dataobject.user.AdminUserDO;
import cn.iocoder.yudao.module.system.service.mail.MailLogService;
import cn.iocoder.yudao.module.system.service.user.AdminUserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.convertSet;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.filterList;

@Tag(name = "管理后台 - 邮件日志")
@RestController
@RequestMapping("/system/mail-log")
@Validated
public class MailLogController {

    @Resource
    private MailLogService mailLogService;
    @Resource
    private AdminUserService userService;

    @GetMapping("/page")
    @Operation(summary = "查询邮件日志分页")
    @PreAuthorize("@ss.hasPermission('system:mail-log:query')")
    public CommonResult<PageResult<MailLogRespVO>> getMailLogPage(@Valid MailLogPageReqVO pageVO) {
        PageResult<MailLogDO> pageResult = mailLogService.getMailLogPage(pageVO);
        PageResult<MailLogRespVO> result = BeanUtils.toBean(pageResult, MailLogRespVO.class);
        fillRecipientInfo(result.getList());
        return success(result);
    }

    @GetMapping("/get")
    @Operation(summary = "查询邮件日志")
    @Parameter(name = "id", description = "编号", required = true, example = "1024")
    @PreAuthorize("@ss.hasPermission('system:mail-log:query')")
    public CommonResult<MailLogRespVO> getMailLog(@RequestParam("id") Long id) {
        MailLogDO log = mailLogService.getMailLog(id);
        MailLogRespVO result = BeanUtils.toBean(log, MailLogRespVO.class);
        if (result != null) {
            fillRecipientInfo(List.of(result));
        }
        return success(result);
    }

    private void fillRecipientInfo(List<MailLogRespVO> logs) {
        // 会员和后台用户可能同号，只为后台用户补充当前可见的员工信息。
        List<MailLogRespVO> adminLogs = filterList(logs, log -> log.getUserId() != null
                && Objects.equals(log.getUserType(), UserTypeEnum.ADMIN.getValue().byteValue()));
        if (adminLogs.isEmpty()) {
            return;
        }
        Map<Long, AdminUserDO> users = userService.getUserMap(convertSet(adminLogs, MailLogRespVO::getUserId));
        for (MailLogRespVO log : adminLogs) {
            AdminUserDO user = users.get(log.getUserId());
            if (user != null) {
                log.setUserNickname(user.getNickname());
                log.setEmployeeNo(user.getEmployeeNo());
            }
        }
    }

}
