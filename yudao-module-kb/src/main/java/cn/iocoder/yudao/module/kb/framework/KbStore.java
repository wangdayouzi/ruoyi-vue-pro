package cn.iocoder.yudao.module.kb.framework;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Grant;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.SubjectType;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Visibility;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class KbStore {

    private static final RowMapper<Space> SPACE = (row, index) -> new Space(
            row.getLong("id"), row.getLong("org_id"), row.getString("name"), row.getString("description"),
            Visibility.valueOf(row.getString("visibility")), row.getLong("revision"), row.getString("cover"),
            row.getTimestamp("created_at").toInstant());
    private static final RowMapper<Grant> GRANT = (row, index) -> {
        Timestamp expiry = row.getTimestamp("expires_at");
        return new Grant(SubjectType.valueOf(row.getString("subject_type")), row.getLong("subject_id"),
                row.getBoolean("include_descendants"), row.getLong("actions"),
                expiry == null ? null : expiry.toInstant());
    };

    private final JdbcTemplate jdbc;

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
                        String cover, Instant createdAt) {
    }

    public record SpaceGrant(long spaceId, Grant grant) {
    }

    public List<Organization> organizations() {
        return jdbc.query("SELECT id, code, name, parent_id, virtual_org FROM kb_org WHERE enabled ORDER BY id",
                (row, index) -> new Organization(row.getLong("id"), row.getString("code"), row.getString("name"),
                        row.getObject("parent_id", Long.class), row.getBoolean("virtual_org")));
    }

    public List<Membership> memberships(long userId) {
        return jdbc.query("""
                SELECT m.org_id, m.org_admin FROM kb_org_member m JOIN kb_org o ON o.id=m.org_id
                WHERE m.user_id=? AND o.enabled AND m.enabled
                  AND (m.expires_at IS NULL OR m.expires_at>CURRENT_TIMESTAMP)
                """, (row, index) -> new Membership(row.getLong(1), row.getBoolean(2)), userId);
    }

    public Long organizationForTenant(long tenantId) {
        return jdbc.query("""
                SELECT o.id FROM kb_org_department_source s JOIN kb_org o ON o.id=s.org_id
                WHERE s.source_tenant_id=? AND o.enabled
                """, (row, index) -> row.getLong(1), tenantId).stream().findFirst().orElse(null);
    }

    public List<Long> departmentsForAccount(long tenantId, Long sourceDepartmentId) {
        if (sourceDepartmentId == null) return List.of();
        return jdbc.queryForList("""
                SELECT d.id FROM kb_department d
                JOIN kb_org_department_source s ON s.source_tenant_id=d.source_tenant_id AND s.org_id=d.org_id
                JOIN system_dept sd ON sd.id=d.source_department_id AND sd.tenant_id=d.source_tenant_id
                WHERE d.source_tenant_id=? AND d.source_department_id=? AND d.enabled AND sd.status=0 AND sd.deleted=0
                """, Long.class, tenantId, sourceDepartmentId);
    }

    public Set<Long> liveDepartmentAncestors(long tenantId, long departmentId) {
        return new LinkedHashSet<>(jdbc.queryForList("""
                WITH RECURSIVE ancestors(id) AS (
                    SELECT parent_id FROM system_dept
                    WHERE id=? AND tenant_id=? AND status=0 AND deleted=0
                    UNION
                    SELECT d.parent_id FROM ancestors a JOIN system_dept d ON d.id=a.id
                    WHERE d.tenant_id=? AND d.status=0 AND d.deleted=0
                )
                SELECT mapped.id FROM ancestors a
                JOIN system_dept d ON d.id=a.id AND d.tenant_id=? AND d.status=0 AND d.deleted=0
                JOIN kb_department mapped ON mapped.source_department_id=d.id AND mapped.source_tenant_id=d.tenant_id
                JOIN kb_org_department_source s ON s.source_tenant_id=mapped.source_tenant_id AND s.org_id=mapped.org_id
                WHERE mapped.enabled AND d.id<>?
                """, Long.class, departmentId, tenantId, tenantId, tenantId, departmentId));
    }

    public List<Department> departments() {
        return jdbc.query("""
                SELECT d.id,d.org_id,d.parent_id,d.name FROM kb_department d
                JOIN kb_org o ON o.id=d.org_id WHERE d.enabled AND o.enabled
                """, (row, index) -> new Department(row.getLong(1), row.getLong(2),
                row.getObject(3, Long.class), row.getString(4)));
    }

    public List<Long> departmentMemberships(long userId) {
        return jdbc.queryForList("""
                SELECT d.id FROM kb_department_member dm JOIN kb_department d ON d.id=dm.department_id
                JOIN kb_org_member m ON m.org_id=dm.org_id AND m.user_id=dm.user_id
                JOIN kb_org o ON o.id=m.org_id
                WHERE dm.user_id=? AND d.enabled AND o.enabled AND m.enabled
                  AND (m.expires_at IS NULL OR m.expires_at>CURRENT_TIMESTAMP)
                """, Long.class, userId);
    }

    public List<Long> administeredSpaces(long userId) {
        return jdbc.queryForList("SELECT space_id FROM kb_space_admin WHERE user_id=?", Long.class, userId);
    }

    public List<Space> spaces() {
        return jdbc.query("SELECT * FROM kb_space WHERE deleted_at IS NULL ORDER BY id DESC", SPACE);
    }

    public Space space(long id, boolean lock) {
        String sql = "SELECT * FROM kb_space WHERE id=? AND deleted_at IS NULL" + (lock ? " FOR UPDATE" : "");
        return jdbc.query(sql, SPACE, id).stream().findFirst().orElse(null);
    }

    public record DeletedSpace(long id, long orgId, String name, long revision, Instant deletedAt) {
    }

    public List<DeletedSpace> deletedSpaces() {
        return jdbc.query("""
                SELECT id,org_id,name,revision,deleted_at FROM kb_space
                WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC,id DESC
                """, this::mapDeletedSpace);
    }

    public List<DeletedSpace> deletedSpaces(long administrator) {
        return jdbc.query("""
                SELECT s.id,s.org_id,s.name,s.revision,s.deleted_at
                FROM kb_space s JOIN kb_space_admin a ON a.space_id=s.id
                WHERE a.user_id=? AND s.deleted_at IS NOT NULL ORDER BY s.deleted_at DESC,s.id DESC
                """, this::mapDeletedSpace, administrator);
    }

    public DeletedSpace lockDeletedSpace(long id) {
        return jdbc.query("""
                SELECT id,org_id,name,revision,deleted_at FROM kb_space WHERE id=? AND deleted_at IS NOT NULL FOR UPDATE
                """, this::mapDeletedSpace, id).stream().findFirst().orElse(null);
    }

    private DeletedSpace mapDeletedSpace(ResultSet row, int index) throws SQLException {
        return new DeletedSpace(row.getLong("id"), row.getLong("org_id"), row.getString("name"),
                row.getLong("revision"), row.getTimestamp("deleted_at").toInstant());
    }

    public void markSpaceDeleted(long id, Long actorId) {
        jdbc.update("""
                UPDATE kb_space SET deleted_at=CASE WHEN ? THEN CURRENT_TIMESTAMP ELSE NULL END,
                    deleted_by=?,revision=revision+1 WHERE id=?
                """, actorId != null, actorId, id);
        jdbc.update("""
                INSERT INTO kb_search_event(node_id,operation)
                SELECT node_id,'UPSERT' FROM kb_document WHERE space_id=? AND published_at IS NOT NULL
                """, id);
    }

    public List<Grant> grants(long spaceId) {
        return jdbc.query("SELECT * FROM kb_space_grant WHERE space_id=? ORDER BY subject_type, subject_id",
                GRANT, spaceId);
    }

    public List<SpaceGrant> grants() {
        return jdbc.query("SELECT * FROM kb_space_grant", (row, index) ->
                new SpaceGrant(row.getLong("space_id"), GRANT.mapRow(row, index)));
    }

    public List<Long> admins(long id) {
        return jdbc.queryForList("SELECT user_id FROM kb_space_admin WHERE space_id=? ORDER BY user_id",
                Long.class, id);
    }

    public Long createSpace(long actor, long orgId, String name, String description,
                            Visibility visibility, UUID requestId, String cover) {
        return jdbc.queryForList("""
                INSERT INTO kb_space(org_id,name,description,visibility,created_by,request_id,cover)
                VALUES (?,?,?,?,?,?,?)
                ON CONFLICT (created_by,request_id) DO NOTHING
                RETURNING id
                """, Long.class, orgId, name, description, visibility.name(), actor, requestId, cover)
                .stream().findFirst().orElse(null);
    }

    public Space existingRequest(long actor, UUID requestId) {
        return jdbc.query("SELECT * FROM kb_space WHERE created_by=? AND request_id=?", SPACE,
                actor, requestId).stream().findFirst().orElse(null);
    }

    public void lockOrganization(long orgId) {
        jdbc.queryForObject("SELECT id FROM kb_org WHERE id=? FOR UPDATE", Long.class, orgId);
    }

    public void updateSpace(long id, String name, String description, Visibility visibility, String cover) {
        jdbc.update("UPDATE kb_space SET name=?,description=?,visibility=?,cover=?,revision=revision+1 WHERE id=?",
                name, description, visibility.name(), cover, id);
    }

    public void bumpSpace(long id) {
        jdbc.update("UPDATE kb_space SET revision=revision+1 WHERE id=?", id);
    }

    public void replaceAdmins(long id, List<Long> admins) {
        jdbc.update("DELETE FROM kb_space_admin WHERE space_id=?", id);
        jdbc.batchUpdate("INSERT INTO kb_space_admin(space_id,user_id) VALUES (?,?)",
                admins.stream().map(user -> new Object[]{id, user}).toList());
    }

    public void replaceGrants(long id, List<Grant> grants) {
        jdbc.update("DELETE FROM kb_space_grant WHERE space_id=?", id);
        jdbc.batchUpdate("""
                INSERT INTO kb_space_grant(space_id,subject_type,subject_id,include_descendants,actions,expires_at)
                VALUES (?,?,?,?,?,?)
                """, grants.stream().map(grant -> new Object[]{id, grant.subjectType().name(), grant.subjectId(),
                grant.includeDescendants(), grant.actions(),
                grant.expiresAt() == null ? null : Timestamp.from(grant.expiresAt())}).toList());
    }

    public void saveMembership(long orgId, long userId, boolean admin) {
        saveMembership(orgId, userId, admin, true, null);
    }

    public void saveMembership(long orgId, long userId, boolean admin, boolean enabled, java.time.Instant expiresAt) {
        jdbc.update("""
                INSERT INTO kb_org_member(org_id,user_id,org_admin,enabled,expires_at) VALUES (?,?,?,?,?)
                ON CONFLICT (org_id,user_id) DO UPDATE
                SET org_admin=EXCLUDED.org_admin,enabled=EXCLUDED.enabled,expires_at=EXCLUDED.expires_at
                """, orgId, userId, admin, enabled, expiresAt == null ? null : Timestamp.from(expiresAt));
    }

    public long bindDepartmentSource(long tenantId, long orgId) {
        jdbc.update("""
                INSERT INTO kb_org_department_source(source_tenant_id,org_id) VALUES (?,?)
                ON CONFLICT (source_tenant_id) DO NOTHING
                """, tenantId, orgId);
        return jdbc.queryForObject("""
                SELECT org_id FROM kb_org_department_source WHERE source_tenant_id=? FOR UPDATE
                """, Long.class, tenantId);
    }

    public void replaceSourceDepartments(long tenantId, long orgId, List<SourceDepartment> departments,
                                         List<SourceAssignment> assignments) {
        jdbc.update("UPDATE kb_department SET enabled=false,parent_id=NULL WHERE source_tenant_id=? AND org_id=?",
                tenantId, orgId);
        jdbc.batchUpdate("""
                INSERT INTO kb_department(org_id,source_tenant_id,source_department_id,name)
                VALUES (?,?,?,?) ON CONFLICT (source_tenant_id,source_department_id)
                DO UPDATE SET enabled=true,name=EXCLUDED.name
                """, departments.stream().map(d -> new Object[]{orgId, tenantId, d.id(), d.name()}).toList());
        jdbc.batchUpdate("""
                UPDATE kb_department child SET parent_id=parent.id FROM kb_department parent
                WHERE child.org_id=? AND child.source_tenant_id=? AND child.source_department_id=?
                  AND parent.org_id=child.org_id AND parent.source_tenant_id=child.source_tenant_id
                  AND parent.source_department_id=? AND parent.enabled
                """, departments.stream().filter(d -> d.parentId() != null && d.parentId() > 0)
                .map(d -> new Object[]{orgId, tenantId, d.id(), d.parentId()}).toList());
        jdbc.update("""
                DELETE FROM kb_department_member m USING kb_department d
                WHERE m.department_id=d.id AND d.org_id=? AND d.source_tenant_id=?
                """, orgId, tenantId);
        jdbc.batchUpdate("""
                INSERT INTO kb_department_member(department_id,org_id,user_id)
                SELECT d.id,d.org_id,m.user_id
                FROM kb_department d JOIN kb_org_member m ON m.org_id=d.org_id
                WHERE d.org_id=? AND d.source_tenant_id=? AND d.source_department_id=?
                  AND d.enabled AND m.user_id=? AND m.enabled
                  AND (m.expires_at IS NULL OR m.expires_at>CURRENT_TIMESTAMP)
                ON CONFLICT DO NOTHING
                """, assignments.stream().map(a -> new Object[]{orgId, tenantId, a.departmentId(), a.userId()}).toList());
    }

    public int activePublicShares(long spaceId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM kb_share s JOIN kb_node n ON n.id=s.node_id
                WHERE n.space_id=? AND s.share_scope='PUBLIC'
                  AND s.revoked_at IS NULL AND s.expires_at>CURRENT_TIMESTAMP
                """, Integer.class, spaceId);
    }

    public int revokePublicShares(long spaceId, long actor) {
        return jdbc.update("""
                UPDATE kb_share s SET revoked_at=CURRENT_TIMESTAMP,revoked_by=?
                FROM kb_node n WHERE n.id=s.node_id AND n.space_id=?
                  AND s.share_scope='PUBLIC' AND s.revoked_at IS NULL AND s.expires_at>CURRENT_TIMESTAMP
                """, actor, spaceId);
    }

    public int revokePublicSharesInSubtree(long spaceId, long rootId, long actor) {
        return jdbc.update("""
                WITH RECURSIVE subtree(id) AS (
                    SELECT id FROM kb_node WHERE id=? AND space_id=?
                    UNION
                    SELECT n.id FROM kb_node n JOIN subtree parent ON parent.id=n.parent_id WHERE n.space_id=?
                )
                UPDATE kb_share SET revoked_at=CURRENT_TIMESTAMP,revoked_by=?
                WHERE node_id IN (SELECT id FROM subtree) AND share_scope='PUBLIC'
                  AND revoked_at IS NULL AND expires_at>CURRENT_TIMESTAMP
                """, rootId, spaceId, spaceId, actor);
    }

    public void audit(long actor, Long actorOrg, Long spaceId, String action) {
        jdbc.update("INSERT INTO kb_audit(actor_id,actor_org_id,space_id,action) VALUES (?,?,?,?)",
                actor, actorOrg, spaceId, action);
    }

    public void auditNode(long actorId, Long actorOrg, long spaceId, long nodeId, String action) {
        jdbc.update("INSERT INTO kb_audit(actor_id,actor_org_id,space_id,node_id,action) VALUES (?,?,?,?,?)",
                actorId, actorOrg, spaceId, nodeId, action);
    }
}
