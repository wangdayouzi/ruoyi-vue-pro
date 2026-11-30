package cn.iocoder.yudao.module.reagent.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

@RestController
@RequiredArgsConstructor
@RequestMapping("/reagent/shared-people")
public class ReagentSharedPeopleController {
    private final AdminUserApi users;

    @GetMapping("/simple-list")
    @PreAuthorize("@ss.hasAnyPermissions('reagent:matrix-inbound:query', 'reagent:matrix-inbound:create', "
            + "'reagent:sample-loan:query', 'reagent:sample-loan:create', 'reagent:sample-loan:update', "
            + "'reagent:label-print:print')")
    public CommonResult<List<Person>> simpleList() {
        return success(TenantUtils.executeIgnore(() ->
                users.getUserListByStatus(0).stream().map(user -> new Person(user.getId(), user.getNickname())).toList()));
    }

    public record Person(Long id, String nickname) {}
}
