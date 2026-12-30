package cn.iocoder.yudao.module.system.api.permission;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;

import java.util.Collection;
import java.util.Set;

/**
 * 权限 API 接口
 *
 * @author 芋道源码
 */
public interface PermissionApi extends PermissionCommonApi {

    /**
     * 查询拥有指定角色的用户编号集合
     *
     * @param roleIds 角色编号集合
     * @return 用户编号集合
     */
    Set<Long> getUserRoleIdListByRoleIds(Collection<Long> roleIds);

    /**
     * 批量查询当前租户中拥有全部指定权限的启用用户。候选编号为 null 时查询全租户，为空时返回空集。
     */
    Set<Long> getEnabledUserIdsWithAllPermissions(Collection<Long> userIds, Set<String> permissions);

    /**
     * 查询用户拥有的、开启状态的角色标识集合
     *
     * @param userId 用户编号
     * @return 角色标识集合
     */
    Set<String> getEnabledUserRoleCodeList(Long userId);

}
