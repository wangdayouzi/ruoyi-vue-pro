package cn.iocoder.yudao.module.system.controller.admin.user.vo.user;

import java.util.List;

public record UserTenantTransferOptionsVO(Long targetTenantId, String targetTenantName,
                                          List<Department> departments, List<Option> roles, List<Option> posts) {

    public record Option(Long id, String name) {
    }

    public record Department(Long id, Long parentId, String name) {
    }
}
