package cn.iocoder.yudao.module.kb.framework;

import cn.hutool.core.collection.CollUtil;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Grant;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Visibility;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbSpaceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class KbStore {

    private static final int DIRECTORY_BATCH_SIZE = 1000;

    private final KbSpaceMapper mapper;

    public record Organization(long id, String code, String name, Long parentId, boolean virtualOrg) {
    }

    public record Membership(long orgId, boolean admin) {
    }

    public record Department(long id, long orgId, Long parentId, String name) {
    }

    public record SourceDepartment(long id, Long parentId, String name) {
    }

    public record SourceAssignment(long userId, long departmentId) {
    }

    public static final String COVER_PATTERN = "^(?:BLUE|GREEN|AMBER|SLATE|#[0-9a-fA-F]{6})$";

    public record Space(long id, long orgId, String name, String description, Visibility visibility, long revision,
                        String cover, String coverImage, boolean watermarkEnabled, Instant createdAt) {
    }

    public record SpaceGrant(long spaceId, Grant grant) {
    }

    public List<Organization> organizations() {
        return mapper.organizations();
    }

    public List<Membership> memberships(long userId) {
        return mapper.memberships(userId);
    }

    public Long organizationForTenant(long tenantId) {
        return mapper.organizationForTenant(tenantId);
    }

    public List<Long> departmentsForAccount(long tenantId, Long sourceDepartmentId) {
        if (sourceDepartmentId == null) return List.of();
        return mapper.departmentsForAccount(tenantId, sourceDepartmentId);
    }

    public Set<Long> liveDepartmentAncestors(long tenantId, long departmentId) {
        return new LinkedHashSet<>(mapper.liveDepartmentAncestors(departmentId, tenantId));
    }

    public List<Department> departments() {
        return mapper.departments();
    }

    public List<Long> departmentMemberships(long userId) {
        return mapper.departmentMemberships(userId);
    }

    public List<Long> administeredSpaces(long userId) {
        return mapper.administeredSpaces(userId);
    }

    public List<Space> spaces() {
        return mapper.spaces();
    }

    public Space space(long id, boolean lock) {
        return mapper.space(id, lock);
    }

    public record DeletedSpace(long id, long orgId, String name, long revision, Instant deletedAt) {
    }

    public List<DeletedSpace> deletedSpaces() {
        return mapper.deletedSpaces();
    }

    public List<DeletedSpace> deletedSpaces(long administrator) {
        return mapper.deletedSpacesByAdmin(administrator);
    }

    public DeletedSpace lockDeletedSpace(long id) {
        return mapper.lockDeletedSpace(id);
    }

    public void markSpaceDeleted(long id, Long actorId) {
        mapper.markSpaceDeleted(actorId != null, actorId, id);
        mapper.queueSpace(id);
    }

    public List<Grant> grants(long spaceId) {
        return mapper.grants(spaceId);
    }

    public List<SpaceGrant> grants() {
        return mapper.allGrants().stream().map(row -> new SpaceGrant(row.resourceId(), row.grant())).toList();
    }

    public List<Long> admins(long id) {
        return mapper.admins(id);
    }

    public Long createSpace(long actor, long orgId, String name, String description,
                            Visibility visibility, UUID requestId, String cover, String coverImage, boolean watermarkEnabled) {
        return mapper.createSpace(orgId, name, description, visibility.name(), actor, requestId, cover, coverImage, watermarkEnabled);
    }

    public boolean watermarkEnabled(long nodeId) {
        return mapper.watermarkEnabled(nodeId);
    }

    public Space existingRequest(long actor, UUID requestId) {
        return mapper.existingRequest(actor, requestId);
    }

    public void lockOrganization(long orgId) {
        mapper.lockOrganization(orgId);
    }

    public void updateSpace(long id, String name, String description, Visibility visibility, String cover, String coverImage, boolean watermarkEnabled) {
        mapper.updateSpace(name, description, visibility.name(), cover, coverImage, watermarkEnabled, id);
    }

    public void bumpSpace(long id) {
        mapper.bumpSpace(id);
    }

    public void replaceAdmins(long id, List<Long> admins) {
        mapper.clearAdmins(id);
        if (!admins.isEmpty()) mapper.addAdmins(id, admins);
    }

    public void replaceGrants(long id, List<Grant> grants) {
        mapper.clearGrants(id);
        if (!grants.isEmpty()) mapper.addGrants(id, grants);
    }

    public void saveMembership(long orgId, long userId, boolean admin) {
        saveMembership(orgId, userId, admin, true, null);
    }

    public void saveMembership(long orgId, long userId, boolean admin, boolean enabled, java.time.Instant expiresAt) {
        mapper.saveMembership(orgId, userId, admin,
                enabled, expiresAt);
    }

    public long bindDepartmentSource(long tenantId, long orgId) {
        mapper.bindDepartmentSource(tenantId, orgId);
        return mapper.lockDepartmentSource(tenantId);
    }

    public void replaceSourceDepartments(long tenantId, long orgId, List<SourceDepartment> departments,
                                         List<SourceAssignment> assignments) {
        mapper.disableDepartments(tenantId, orgId);
        var batches = CollUtil.split(departments, DIRECTORY_BATCH_SIZE);
        batches.forEach(batch -> mapper.upsertDepartments(orgId, tenantId, batch));
        // A parent may be in a later batch.
        batches.forEach(batch -> mapper.updateParents(orgId, tenantId, batch));
        mapper.clearAssignments(orgId, tenantId);
        CollUtil.split(assignments, DIRECTORY_BATCH_SIZE)
                .forEach(batch -> mapper.addAssignments(orgId, tenantId, batch));
    }

    public int activePublicShares(long spaceId) {
        return mapper.activePublicShares(spaceId);
    }

    public int revokePublicShares(long spaceId, long actor) {
        return mapper.revokePublicShares(actor, spaceId);
    }

    public int revokePublicSharesInSubtree(long spaceId, long rootId, long actor) {
        return mapper.revokePublicSharesInSubtree(rootId, spaceId, actor);
    }

    public void audit(long actor, Long actorOrg, Long spaceId, String action) {
        mapper.audit(actor, actorOrg, spaceId, action);
    }

    public void auditNode(long actorId, Long actorOrg, long spaceId, long nodeId, String action) {
        mapper.auditNode(actorId, actorOrg, spaceId, nodeId, action);
    }
}
