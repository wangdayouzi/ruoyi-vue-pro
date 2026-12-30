package cn.iocoder.yudao.module.quality.service.review;

import cn.iocoder.yudao.module.system.api.permission.PermissionApi;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.List;
import java.util.Set;

import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;

/** 下拉、报告指派和邮件通知均按当前租户的实际回复权限判断。 */
@Service
@RequiredArgsConstructor
public class QualityResponderService {

    private static final Set<String> REQUIRED = Set.of("quality:reply:query", "quality:reply:submit");
    private final PermissionApi permissions;

    public List<Long> responderIds() {
        return permissions.getEnabledUserIdsWithAllPermissions(null, REQUIRED).stream().sorted().toList();
    }

    public Set<Long> eligibleIds(Collection<Long> assigned) {
        if (assigned == null || assigned.isEmpty()) return Set.of();
        return permissions.getEnabledUserIdsWithAllPermissions(assigned, REQUIRED);
    }

    public void validate(Collection<Long> userIds) {
        check(userIds != null && !userIds.isEmpty(), "请指定至少一名回复人");
        check(eligibleIds(userIds).containsAll(userIds),
                "指定回复人中有人员已停用或没有发现项回复权限，请重新选择");
    }
}
