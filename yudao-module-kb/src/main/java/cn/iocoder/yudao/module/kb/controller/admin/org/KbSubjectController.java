package cn.iocoder.yudao.module.kb.controller.admin.org;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.SubjectType;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/subject")
@RequiredArgsConstructor
public class KbSubjectController {

    private final JdbcTemplate jdbc;
    private final KbStore store;
    private final KbIdentityService identity;
    private final KbSpaceService spaces;
    private final KbNodeService nodes;

    public enum Scope { CREATE, SPACE, ROOT_ACL, NODE_ACL, SHARE }

    public record Option(long id, String name) {
    }

    @GetMapping("/search")
    @PreAuthorize("""
            (#scope.name() == 'CREATE' && @ss.hasPermission('kb:space:create'))
            || (#scope.name() == 'SPACE' && @ss.hasAnyPermissions('kb:space:grant','kb:space:admin'))
            || ((#scope.name() == 'ROOT_ACL' || #scope.name() == 'NODE_ACL') && @ss.hasPermission('kb:node:grant'))
            || (#scope.name() == 'SHARE' && @ss.hasPermission('kb:document:share'))
            """)
    public CommonResult<List<Option>> search(@RequestParam Scope scope, @RequestParam long resourceId,
                                             @RequestParam long orgId, @RequestParam SubjectType type,
                                             @RequestParam String keyword) {
        var actor = identity.resolve(getLoginUserId());
        switch (scope) {
            case CREATE -> {
                if (spaces.creationOrganizations(actor).stream().noneMatch(org -> org.id() == resourceId)) {
                    throw exception(FORBIDDEN);
                }
            }
            case SPACE -> spaces.administrators(actor, resourceId);
            case ROOT_ACL -> nodes.defaultAcl(actor, resourceId);
            case NODE_ACL -> nodes.require(actor, resourceId, Action.GRANT);
            case SHARE -> nodes.require(actor, resourceId, Action.SHARE);
        }
        if (store.organizations().stream().noneMatch(org -> org.id() == orgId)) throw exception(NOT_FOUND);
        String term = keyword.trim();
        if (term.length() > 60) throw invalidParamException("搜索词过长");
        if (term.isEmpty() || type == SubjectType.ORG || scope == Scope.SHARE && type != SubjectType.USER) {
            return success(List.of());
        }
        if (type == SubjectType.DEPT) {
            return success(jdbc.query("""
                    SELECT id,name FROM kb_department WHERE org_id=? AND enabled
                      AND (strpos(lower(name),lower(?))>0 OR CAST(id AS text)=?)
                    ORDER BY name,id LIMIT 30
                    """, (row, index) -> new Option(row.getLong(1), row.getString(2)), orgId, term, term));
        }
        var candidates = jdbc.query("""
                SELECT u.id,u.nickname FROM system_users u
                WHERE (EXISTS(SELECT 1 FROM kb_org_department_source s
                              WHERE s.source_tenant_id=u.tenant_id AND s.org_id=?)
                       OR (COALESCE(u.tenant_id,0)<=0
                           AND EXISTS(SELECT 1 FROM kb_org_member m WHERE m.user_id=u.id AND m.org_id=? AND m.enabled
                                      AND (m.expires_at IS NULL OR m.expires_at>CURRENT_TIMESTAMP))))
                  AND u.deleted=0 AND u.status=0 AND (strpos(lower(u.nickname),lower(?))>0 OR CAST(u.id AS text)=?)
                ORDER BY u.nickname,u.id LIMIT 30
                """, (row, index) -> new Option(row.getLong(1), row.getString(2)), orgId, orgId, term, term);
        if (scope == Scope.SHARE) {
            candidates = candidates.stream().filter(candidate -> {
                try {
                    nodes.require(identity.resolve(candidate.id()), resourceId, Action.VIEW);
                    return true;
                } catch (ServiceException denied) {
                    return false;
                }
            }).toList();
        }
        return success(candidates);
    }
}
