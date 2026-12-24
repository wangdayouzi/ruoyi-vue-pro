package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Grant;
import cn.iocoder.yudao.module.kb.framework.KbStore.DeletedSpace;
import cn.iocoder.yudao.module.kb.framework.KbStore.Department;
import cn.iocoder.yudao.module.kb.framework.KbStore.Membership;
import cn.iocoder.yudao.module.kb.framework.KbStore.Organization;
import cn.iocoder.yudao.module.kb.framework.KbStore.SourceAssignment;
import cn.iocoder.yudao.module.kb.framework.KbStore.SourceDepartment;
import cn.iocoder.yudao.module.kb.framework.KbStore.Space;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbSpaceMapper {

    boolean watermarkEnabled(@Param("nodeId") long nodeId);

    List<Organization> organizations();

    List<Membership> memberships(@Param("userId") long userId);

    Long organizationForTenant(@Param("tenantId") long tenantId);

    List<Long> departmentsForAccount(@Param("tenantId") long tenantId,
                                     @Param("sourceDepartmentId") Long sourceDepartmentId);

    List<Long> liveDepartmentAncestors(@Param("departmentId") long departmentId, @Param("tenantId") long tenantId);

    List<Department> departments();

    List<Long> departmentMemberships(@Param("userId") long userId);

    List<Long> administeredSpaces(@Param("userId") long userId);

    List<Space> spaces();

    Space space(@Param("id") long id, @Param("lock") boolean lock);

    List<DeletedSpace> deletedSpaces();

    List<DeletedSpace> deletedSpacesByAdmin(@Param("administrator") long administrator);

    DeletedSpace lockDeletedSpace(@Param("id") long id);

    int markSpaceDeleted(@Param("deleted") boolean deleted, @Param("actorId") Long actorId, @Param("id") long id);

    int queueSpace(@Param("id") long id);

    List<Grant> grants(@Param("spaceId") long spaceId);

    List<KbGrantRow> allGrants();

    List<Long> admins(@Param("id") long id);

    Long createSpace(@Param("orgId") long orgId,
                           @Param("name") String name,
                           @Param("description") String description,
                           @Param("visibility") String visibility,
                           @Param("actor") long actor,
                           @Param("requestId") UUID requestId,
                           @Param("cover") String cover, @Param("coverImage") String coverImage,
                           @Param("watermarkEnabled") boolean watermarkEnabled);

    Space existingRequest(@Param("actor") long actor, @Param("requestId") UUID requestId);

    Long lockOrganization(@Param("orgId") long orgId);

    int updateSpace(@Param("name") String name,
                    @Param("description") String description,
                    @Param("visibility") String visibility,
                    @Param("cover") String cover, @Param("coverImage") String coverImage,
                    @Param("watermarkEnabled") boolean watermarkEnabled, @Param("id") long id);

    int bumpSpace(@Param("id") long id);

    int clearAdmins(@Param("id") long id);

    int addAdmins(@Param("id") long id, @Param("admins") Collection<Long> admins);

    int clearGrants(@Param("id") long id);

    int addGrants(@Param("id") long id, @Param("grants") Collection<Grant> grants);

    int saveMembership(@Param("orgId") long orgId,
                       @Param("userId") long userId,
                       @Param("admin") boolean admin,
                       @Param("enabled") boolean enabled,
                       @Param("expiresAt") Instant expiresAt);

    int bindDepartmentSource(@Param("tenantId") long tenantId, @Param("orgId") long orgId);

    Long lockDepartmentSource(@Param("tenantId") long tenantId);

    int disableDepartments(@Param("tenantId") long tenantId, @Param("orgId") long orgId);

    int upsertDepartments(@Param("orgId") long orgId,
                          @Param("tenantId") long tenantId,
                          @Param("departments") Collection<SourceDepartment> departments);

    int updateParents(@Param("orgId") long orgId,
                      @Param("tenantId") long tenantId,
                      @Param("departments") Collection<SourceDepartment> departments);

    int clearAssignments(@Param("orgId") long orgId, @Param("tenantId") long tenantId);

    int addAssignments(@Param("orgId") long orgId,
                       @Param("tenantId") long tenantId,
                       @Param("assignments") Collection<SourceAssignment> assignments);

    Integer activePublicShares(@Param("spaceId") long spaceId);

    int revokePublicShares(@Param("actor") long actor, @Param("spaceId") long spaceId);

    int revokePublicSharesInSubtree(@Param("rootId") long rootId,
                                    @Param("spaceId") long spaceId,
                                    @Param("actor") long actor);

    int audit(@Param("actor") long actor,
              @Param("actorOrg") Long actorOrg,
              @Param("spaceId") Long spaceId,
              @Param("action") String action);

    int auditNode(@Param("actorId") long actorId,
                  @Param("actorOrg") Long actorOrg,
                  @Param("spaceId") long spaceId,
                  @Param("nodeId") long nodeId,
                  @Param("action") String action);
}
