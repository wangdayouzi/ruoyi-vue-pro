package cn.iocoder.yudao.module.kb.node;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Grant;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.SubjectType;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Visibility;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService.Reader;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbPermissionMapper;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService.Tree;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.AclMode;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.Node;
import cn.iocoder.yudao.module.kb.org.KbSubjectService;
import cn.iocoder.yudao.module.kb.org.KbSubjectService.GrantView;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import cn.iocoder.yudao.module.kb.space.KbSpaceService.GrantInput;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class KbPermissionPreview {

    private final KbNodeService nodes;
    private final KbSpaceService spaces;
    private final KbNodeStore nodeStore;
    private final KbStore store;
    private final KbIdentityService identity;
    private final KbSubjectService subjects;
    private final KbPermissionMapper mapper;

    public record Subject(@NotNull SubjectType subjectType, @Positive long subjectId, boolean includeDescendants) {
    }

    public record Limit(Subject subject, Integer members, Map<Action, Integer> eligible, Set<Action> delegable) {
    }

    public record Change(boolean library, @NotNull AclMode mode, boolean retainVisitor,
                         @Size(max = 500) List<@NotNull @Valid GrantInput> grants) {
    }

    public record Access(Set<Action> limit, Set<Action> effective, String source, String reason,
                         List<GrantView> libraryGrants, List<GrantView> contentGrants) {
    }

    public record Comparison(Access current, Access proposed) {
    }

    record Snapshot(Tree tree, List<Grant> library, Set<Long> admins) {
        Tree forReader(Principal reader, Set<Long> sharedDrafts) {
            var space = tree.space().forReader(reader, admins, library, tree.now());
            return new Tree(space, tree.items(), tree.grants(), tree.defaults(), tree.now(), reader, sharedDrafts);
        }
    }

    private Snapshot snapshot(Tree tree) {
        return new Snapshot(tree, store.grants(tree.space().id()), Set.copyOf(store.admins(tree.space().id())));
    }

    private Tree authorized(Principal actor, long spaceId, Long nodeId, boolean full) {
        if (nodeId != null) {
            Tree tree = full ? nodes.treeFor(actor, spaceId) : nodes.pathFor(actor, nodeId, true);
            if (tree.space().id() != spaceId) throw exception(FORBIDDEN);
            nodes.requireAction(tree, nodeId, Action.GRANT);
            return tree;
        }
        var space = spaces.get(actor, spaceId);
        if (!space.canManage()) throw exception(FORBIDDEN);
        return full ? nodes.treeFor(actor, spaceId)
                : new Tree(space, Map.of(), Map.of(), nodeStore.defaults(spaceId), Instant.now(), actor, Set.of());
    }

    public List<Limit> limits(Principal actor, long spaceId, Long nodeId, List<Subject> rows) {
        Tree tree = authorized(actor, spaceId, nodeId, false);
        var library = snapshot(tree);
        long allowed = nodeId == null ? Action.mask(tree.space().actions()) : tree.actions(nodeId);
        boolean batch = tree.space().canManage() && (rows.size() > 1
                || rows.stream().anyMatch(s -> s.subjectType() != SubjectType.USER));
        var readers = batch ? identity.readers(mapper.activeMembers()) : List.<Reader>of();
        var caps = new HashMap<Long, Long>();
        for (Reader reader : readers) {
            caps.put(reader.principal().userId(), limit(library, reader.principal()));
        }
        List<Limit> result = new ArrayList<>();
        for (Subject row : rows) {
            if (row.subjectType() == SubjectType.SPACE_VISITOR) throw invalidParamException("授权主体无效");
            var counts = new EnumMap<Action, Integer>(Action.class);
            Integer members = null;
            if (row.subjectType() == SubjectType.USER) {
                long cap = caps.computeIfAbsent(row.subjectId(), id ->
                        identity.enabledAccount(id) ? limit(library, identity.resolve(id)) : 0L);
                members = 1;
                Action.fromMask(cap & allowed).forEach(a -> counts.put(a, 1));
            } else if (batch) {
                var match = new Grant(row.subjectType(), row.subjectId(), row.includeDescendants(), 0, null);
                members = 0;
                for (Reader reader : readers) {
                    if (!KbAuthorization.matches(reader.principal(), match, tree.now())) continue;
                    members++;
                    long cap = caps.get(reader.principal().userId());
                    Action.fromMask(cap).forEach(a -> counts.merge(a, 1, Integer::sum));
                }
            }
            result.add(new Limit(row, members, counts, Action.fromMask(allowed)));
        }
        return result;
    }

    private long limit(Snapshot state, Principal reader) {
        var space = state.tree().space();
        return KbAuthorization.limit(reader, state.admins().contains(reader.userId()), space.orgId(),
                space.visibility(), state.library(), state.tree().now());
    }

    private Snapshot proposed(Snapshot before, Long id, Change input) {
        var tree = before.tree();
        if (input.library() && id != null) throw exception(FORBIDDEN);
        if (input.library()) {
            if (input.grants() == null) throw invalidParamException("请提交库级授权");
            return new Snapshot(tree, spaces.validateNodeGrants(input.grants()), before.admins());
        }
        if (id == null) {
            List<Grant> defaults = input.mode() == AclMode.INHERIT ? null
                    : input.grants() == null ? tree.defaults() : spaces.validateNodeGrants(input.grants());
            return new Snapshot(new Tree(tree.space(), tree.items(), tree.grants(), defaults, tree.now(),
                    tree.actor(), tree.sharedDrafts()), before.library(), before.admins());
        }
        Node current = tree.items().get(id);
        var items = new HashMap<>(tree.items());
        items.put(id, current.withPlacement(current.spaceId(), current.parentId(), input.mode()));
        var entries = new HashMap<>(tree.grants());
        if (input.mode() == AclMode.INHERIT) {
            entries.remove(id);
        } else {
            var source = nodes.currentAcl(tree, current);
            var next = input.grants() == null ? source : spaces.validateNodeGrants(input.grants());
            if (input.grants() != null && input.retainVisitor()) {
                next = new ArrayList<>(next);
                next.addAll(source.stream().filter(g -> g.subjectType() == SubjectType.SPACE_VISITOR).toList());
            }
            entries.put(id, next);
        }
        return new Snapshot(new Tree(tree.space(), items, entries, tree.defaults(), tree.now(), tree.actor(),
                tree.sharedDrafts()), before.library(), before.admins());
    }

    public Comparison compare(Principal actor, long spaceId, Long nodeId, long userId, Change change) {
        Tree tree = authorized(actor, spaceId, nodeId, false);
        if (!tree.space().canManage()) throw exception(FORBIDDEN);
        var reader = identity.resolve(userId);
        Set<Long> drafts = tree.items().values().stream().anyMatch(Node::draft)
                ? Set.copyOf(nodeStore.sharedDrafts(spaceId, userId)) : Set.of();
        Snapshot before = snapshot(tree);
        Snapshot after = proposed(before, nodeId, change);
        return new Comparison(access(before, reader, drafts, nodeId), access(after, reader, drafts, nodeId));
    }

    private Access access(Snapshot state, Principal reader, Set<Long> drafts, Long id) {
        var tree = state.forReader(reader, drafts);
        var space = tree.space();
        var library = new ArrayList<>(state.library());
        var sourceId = sourceId(tree, id);
        var content = new ArrayList<>(sourceId == null ? tree.defaults() == null ? List.<Grant>of() : tree.defaults()
                : tree.grants().getOrDefault(sourceId, List.of()));
        if (space.visibility() == Visibility.INTERNAL) {
            var visitor = new Grant(SubjectType.SPACE_VISITOR, 0, false, KbNodeService.PUBLIC_DEFAULT, null);
            library.add(visitor);
            if (sourceId == null && tree.defaults() != null) content.add(visitor);
        }
        String reason = null;
        if (space.actions().isEmpty()) {
            reason = space.visibility() == Visibility.ORGANIZATION && !reader.organizations().contains(space.orgId())
                    ? "不在本库组织范围内" : "缺少有效的库级发现权限";
        } else if (id != null && tree.path(id).isEmpty()) {
            reason = "草稿或上级路径不可见";
        } else if ((tree.rootActions() & Action.VIEW.bit()) == 0) {
            reason = "根目录缺少查看权限";
        } else if (id != null) {
            for (Node item : tree.path(id)) {
                if (tree.actions(item.id()) == 0) {
                    reason = "「" + item.title() + "」缺少查看权限";
                    break;
                }
            }
        }
        long actions = id == null ? tree.rootActions() : tree.actions(id);
        return new Access(space.actions(), Action.fromMask(reason == null ? actions : 0),
                space.canManage() ? "管理员" : source(tree, id), reason,
                matched(tree, library), matched(tree, content));
    }

    private List<GrantView> matched(Tree tree, List<Grant> grants) {
        return subjects.describeGrants(KbNodeService.grantInputs(grants.stream()
                .filter(g -> KbAuthorization.matches(tree.actor(), g, tree.now())).toList()));
    }

    static Long sourceId(Tree tree, Long id) {
        if (id == null) return null;
        return tree.items().get(id).aclMode() == AclMode.EXPLICIT ? id : tree.inheritedFrom(id);
    }

    static String source(Tree tree, Long id) {
        Long from = sourceId(tree, id);
        if (from != null) return "独立权限 · " + tree.items().get(from).title();
        return tree.defaults() == null ? "库级授权" : "默认内容权限";
    }

    public record Impact(String previousSource, String nextSource, Integer publicLinks,
                         KbPermissionImpact.Summary changes, String moveVersion) {
    }

    public Impact impact(Principal actor, long spaceId, Long nodeId, Change change) {
        Tree tree = authorized(actor, spaceId, nodeId, true);
        if (!tree.space().canManage()) throw exception(FORBIDDEN);
        Snapshot before = snapshot(tree);
        return impact(before, proposed(before, nodeId, change), nodeId, null);
    }

    public Impact moveImpact(Principal actor, long id, KbNodeService.Move input) {
        var plan = nodes.planMove(actor, id, nodes.located(id).spaceId(), input);
        Tree source = plan.source();
        Tree target = plan.target();
        var items = new HashMap<>(target.items());
        var grants = new HashMap<>(target.grants());
        Set<Long> moved = new HashSet<>(plan.descendants());
        moved.add(id);
        for (Long child : moved) {
            Node node = source.items().get(child);
            items.put(child, node.withPlacement(input.spaceId(), child == id ? input.parentId() : node.parentId(),
                    node.aclMode()));
            grants.put(child, source.grants().getOrDefault(child, List.of()));
        }
        Tree next = new Tree(target.space(), items, grants, target.defaults(), source.now(), actor, source.sharedDrafts());
        String version = plan.version(id, input.parentId());
        if (!source.space().canManage() || !target.space().canManage()) {
            return new Impact(source(source, id), source(next, id), null, null, version);
        }
        return impact(snapshot(source), snapshot(next), id, version);
    }

    private Impact impact(Snapshot before, Snapshot after, Long id, String version) {
        var readers = identity.readers(mapper.activeMembers());
        return new Impact(source(before.tree(), id), source(after.tree(), id),
                mapper.publicLinks(before.tree().space().id(), id), KbPermissionImpact.calculate(before, after, id, readers), version);
    }
}
