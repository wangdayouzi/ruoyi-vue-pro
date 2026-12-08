package cn.iocoder.yudao.module.system.controller.admin.user.vo.user;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.Set;

public record UserTenantTransferReqVO(@NotNull Long userId, @NotNull Long sourceTenantId,
                                      @NotNull Long targetTenantId, @NotNull Long deptId,
                                      @NotEmpty Set<@NotNull Long> roleIds,
                                      @NotNull Set<@NotNull Long> postIds) {
}
