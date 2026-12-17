package cn.iocoder.yudao.module.kb.org;

import cn.iocoder.yudao.module.kb.dal.postgresql.KbSubjectMapper;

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

    private final KbSubjectMapper mapper;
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
            return mapper.departments(companyDirectory, orgId, term);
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
            List<Option> candidates = mapper.users(companyDirectory, orgId, term, first, after.name(), after.id());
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
