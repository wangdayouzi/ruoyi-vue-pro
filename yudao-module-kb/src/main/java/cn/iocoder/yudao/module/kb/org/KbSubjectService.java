package cn.iocoder.yudao.module.kb.org;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.SubjectType;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class KbSubjectService {

    private final JdbcTemplate jdbc;
    private final KbStore store;
    private final KbIdentityService identity;
    private final KbSpaceService spaces;
    private final KbNodeService nodes;

    public enum Scope { CREATE, SPACE, ADMIN, ROOT_ACL, NODE_ACL, SHARE, REVIEW }

    public record Option(long id, String name) {
    }

    public record GrantView(SubjectType subjectType, long subjectId, boolean includeDescendants,
                            Set<Action> actions, Instant expiresAt, String subjectName) {
    }

    public List<GrantView> describeGrants(List<KbSpaceService.GrantInput> grants) {
        var userNames = identity.displayNames(grants.stream().filter(grant -> grant.subjectType() == SubjectType.USER)
                .map(KbSpaceService.GrantInput::subjectId).filter(id -> id > 0).distinct().toList());
        Map<Long, String> departmentNames = grants.stream().anyMatch(grant -> grant.subjectType() == SubjectType.DEPT)
                ? store.departments().stream().collect(Collectors.toMap(KbStore.Department::id, KbStore.Department::name))
                : Map.of();
        return grants.stream().map(grant -> new GrantView(grant.subjectType(), grant.subjectId(),
                grant.includeDescendants(), grant.actions(), grant.expiresAt(), switch (grant.subjectType()) {
                    case USER -> userNames.get(grant.subjectId());
                    case DEPT -> departmentNames.get(grant.subjectId());
                    case ORG, SPACE_VISITOR -> null;
                })).toList();
    }

    public List<Option> search(Principal actor, Scope scope, long resourceId, long orgId, SubjectType type,
                               String keyword) {
        switch (scope) {
            case CREATE -> {
                if (spaces.creationOrganizations(actor).stream().noneMatch(org -> org.id() == resourceId)) {
                    throw exception(FORBIDDEN);
                }
            }
            case SPACE -> spaces.grants(actor, resourceId);
            case ADMIN, REVIEW -> spaces.administrators(actor, resourceId);
            case ROOT_ACL -> nodes.defaultAcl(actor, resourceId);
            case NODE_ACL -> nodes.require(actor, resourceId, Action.GRANT);
            case SHARE -> nodes.require(actor, resourceId, Action.SHARE);
        }
        var organization = store.organizations().stream().filter(org -> org.id() == orgId)
                .findFirst().orElseThrow(() -> exception(NOT_FOUND));
        boolean companyDirectory = organization.virtualOrg();
        String term = keyword.trim();
        if (term.length() > 60) throw invalidParamException("搜索词过长");
        if (type == SubjectType.ORG || scope == Scope.SHARE && type != SubjectType.USER) {
            return List.of();
        }
        if (type == SubjectType.DEPT) {
            return jdbc.query("""
                    SELECT id,name FROM kb_department WHERE (? OR org_id=?) AND enabled
                      AND (strpos(lower(name),lower(?))>0 OR CAST(id AS text)=?)
                    ORDER BY name,id LIMIT 30
                    """, (row, index) -> new Option(row.getLong(1), row.getString(2)), companyDirectory, orgId, term, term);
        }
        return searchUsers(companyDirectory, orgId, term,
                scope == Scope.SHARE ? user -> canView(user, resourceId) : null);
    }

    public List<Option> searchAdmins(Principal actor, Long spaceId, String keyword,
                                     List<KbSpaceService.GrantInput> grants) {
        String term = keyword.trim();
        if (term.length() > 60) throw invalidParamException("搜索词过长");
        return searchUsers(true, 0L, term, spaces.adminCandidates(actor, spaceId, grants));
    }

    private List<Option> searchUsers(boolean companyDirectory, long orgId, String term,
                                     java.util.function.LongPredicate eligible) {
        List<Option> selected = new ArrayList<>(30);
        Option after = new Option(0, "");
        boolean first = true;
        while (selected.size() < 30) {
            List<Option> candidates = jdbc.query("""
                    SELECT u.id,COALESCE(u.nickname,'') AS name FROM system_users u
                    WHERE (? OR EXISTS(SELECT 1 FROM kb_org_department_source s
                                  WHERE s.source_tenant_id=u.tenant_id AND s.org_id=?)
                           OR (COALESCE(u.tenant_id,0)<=0
                               AND EXISTS(SELECT 1 FROM kb_org_member m WHERE m.user_id=u.id AND m.org_id=? AND m.enabled
                                           AND (m.expires_at IS NULL OR m.expires_at>CURRENT_TIMESTAMP))))
                      AND u.deleted=0 AND u.status=0
                      AND (strpos(lower(u.nickname),lower(?))>0 OR strpos(lower(u.username),lower(?))>0
                           OR CAST(u.id AS text)=?)
                      AND (? OR (COALESCE(u.nickname,''),u.id)>(?,?))
                    ORDER BY COALESCE(u.nickname,''),u.id LIMIT 30
                    """, (row, index) -> new Option(row.getLong(1), row.getString(2)),
                    companyDirectory, orgId, orgId, term, term, term, first, after.name(), after.id());
            if (eligible == null) return candidates;
            for (Option candidate : candidates) {
                if (eligible.test(candidate.id())) {
                    selected.add(candidate);
                    if (selected.size() == 30) return selected;
                }
            }
            if (candidates.size() < 30) return selected;
            after = candidates.get(candidates.size() - 1);
            first = false;
        }
        return selected;
    }

    private boolean canView(long userId, long nodeId) {
        try {
            nodes.require(identity.resolve(userId), nodeId, Action.VIEW);
            return true;
        } catch (ServiceException denied) {
            return false;
        }
    }
}
