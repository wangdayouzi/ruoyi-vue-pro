package cn.iocoder.yudao.module.kb.node;

import cn.hutool.crypto.digest.DigestUtil;
import cn.iocoder.yudao.framework.common.exception.ErrorCode;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Grant;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.SubjectType;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Visibility;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.AclMode;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.Node;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.NodeType;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import cn.iocoder.yudao.module.kb.space.KbSpaceService.GrantInput;
import cn.iocoder.yudao.module.kb.space.KbSpaceService.SpaceView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class KbNodeService {

    private static final ErrorCode CONFLICT = new ErrorCode(409, "内容位置或权限已变化，请刷新后重试");
    static final long PUBLIC_DEFAULT = Action.DISCOVER.bit() | Action.VIEW.bit() | Action.PREVIEW.bit();

    private final KbNodeStore nodes;
    private final KbStore store;
    private final KbSpaceService spaces;

    public record Create(@Positive long spaceId, @Positive Long parentId, @NotBlank @Size(max = 255) String title,
                         @NotNull UUID requestId) {
    }

    public record Rename(@Positive long revision, @NotBlank @Size(max = 255) String title) {
    }

    public record Move(@Positive long revision, @Positive long spaceId, @Positive Long parentId,
                       @Size(max = 64) String expectedVersion) {
        public Move(long revision, long spaceId, Long parentId) {
            this(revision, spaceId, parentId, null);
        }
    }

    public record UpdateAcl(@Positive long revision, @NotNull AclMode mode,
                            @Size(max = 500) List<@NotNull @Valid GrantInput> grants,
                            boolean retainVisitor, boolean revokePublicLinks) {
        public UpdateAcl(long revision, AclMode mode, List<GrantInput> grants, boolean retainVisitor) {
            this(revision, mode, grants, retainVisitor, false);
        }

        public UpdateAcl(long revision, AclMode mode, List<GrantInput> grants) {
            this(revision, mode, grants, false);
        }
    }

    public record NodeView(long id, long spaceId, Long parentId, NodeType type, String title, AclMode aclMode,
                           long revision, Set<Action> actions, boolean draft, Integer sortOrder) {
    }

    public record TreeView(Set<Action> rootActions, List<NodeView> nodes) {
    }

    public record AclView(AclMode mode, Long inheritsFrom, List<GrantInput> grants) {
    }

    public record MoveSpace(long id, String name) {
    }

    private static long union(List<Grant> entries, Principal actor, Instant now) {
        return entries.stream().filter(grant -> KbAuthorization.matches(actor, grant, now))
                .mapToLong(Grant::actions).reduce(0, (left, right) -> left | right);
    }

    private static long rootActions(SpaceView space, List<Grant> defaults, Principal actor, Instant now) {
        long cap = Action.mask(space.actions());
        if (defaults == null || space.canManage()) return cap;
        long companyRead = space.visibility() == Visibility.INTERNAL ? PUBLIC_DEFAULT : 0;
        return cap & (union(defaults, actor, now) | companyRead);
    }

    record Tree(SpaceView space, Map<Long, Node> items, Map<Long, List<Grant>> grants,
                        List<Grant> defaults, Instant now, Principal actor, Set<Long> sharedDrafts) {
        long rootActions() {
            return KbNodeService.rootActions(space, defaults, actor, now);
        }

        List<Node> path(long id) {
            return path(id, false);
        }

        List<Node> path(long id, boolean includeRecycled) {
            var path = new ArrayDeque<Node>();
            var visited = new HashSet<Long>();
            Long cursor = id;
            while (cursor != null && visited.add(cursor)) {
                Node node = items.get(cursor);
                if (node == null || !includeRecycled && node.recycledAt() != null
                        || node.draft() && node.createdBy() != actor.userId() && !sharedDrafts.contains(node.id())) {
                    return List.of();
                }
                path.addFirst(node);
                cursor = node.parentId();
            }
            return cursor == null ? List.copyOf(path) : List.of();
        }

        long actions(long nodeId) {
            return actions(nodeId, false);
        }

        long actions(long nodeId, boolean includeRecycled) {
            List<Node> path = path(nodeId, includeRecycled);
            long result = rootActions();
            long cap = Action.mask(space.actions());
            if (path.isEmpty() || !has(result, Action.VIEW)) {
                return 0;
            }
            for (Node node : path) {
                result = inheritedActions(node, result, cap);
                if (!has(result, Action.VIEW)) {
                    return 0;
                }
            }
            return result;
        }

        private long inheritedActions(Node node, long parentActions, long cap) {
            return !space.canManage() && node.aclMode() == AclMode.EXPLICIT
                    ? cap & union(grants.getOrDefault(node.id(), List.of()), actor, now) : parentActions;
        }

        List<Long> visibleDocumentIds() {
            long root = rootActions();
            if (!has(root, Action.VIEW)) {
                return List.of();
            }
            long cap = Action.mask(space.actions());
            Map<Long, List<Node>> children = items.values().stream().filter(node -> node.recycledAt() == null)
                    .collect(Collectors.groupingBy(node -> node.parentId() == null ? 0L : node.parentId()));
            record Visit(Node node, long parentActions) {
            }
            var pending = new ArrayDeque<Visit>();
            children.getOrDefault(0L, List.of()).forEach(node -> pending.add(new Visit(node, root)));
            List<Long> visible = new ArrayList<>();
            while (!pending.isEmpty()) {
                Visit visit = pending.removeFirst();
                Node node = visit.node();
                if (node.draft() && node.createdBy() != actor.userId() && !sharedDrafts.contains(node.id())) {
                    continue;
                }
                long actions = inheritedActions(node, visit.parentActions(), cap);
                if (!has(actions, Action.VIEW)) {
                    continue;
                }
                if (node.type() == NodeType.DOCUMENT && !node.draft()) {
                    visible.add(node.id());
                }
                children.getOrDefault(node.id(), List.of()).forEach(child -> pending.add(new Visit(child, actions)));
            }
            return visible;
        }

        Long inheritedFrom(long nodeId) {
            List<Node> path = path(nodeId);
            for (int index = path.size() - 2; index >= 0; index--) {
                Node ancestor = path.get(index);
                if (ancestor.aclMode() == AclMode.EXPLICIT) {
                    return ancestor.id();
                }
            }
            return null;
        }
    }

    public TreeView tree(Principal actor, long spaceId) {
        Tree tree = treeFor(actor, spaceId);
        return new TreeView(Action.fromMask(tree.rootActions()), tree.items().values().stream().sorted(KbNodeStore.DISPLAY_ORDER)
                .map(node -> view(node, tree.actions(node.id()))).filter(Objects::nonNull).toList());
    }

    public List<Long> visibleDocumentIds(Principal actor, long spaceId) {
        return treeFor(actor, spaceId).visibleDocumentIds();
    }

    public record SearchScope(long userId, Set<Long> spaces, Set<Long> managed, Set<Long> explicit) {
        public Long[] explicitIds() {
            return explicit.toArray(Long[]::new);
        }
    }

    /** 批量计算 VIEW。数据库只从可见的父节点向下遍历，子节点授权不能绕过父节点。 */
    public SearchScope searchScope(Principal actor, Long selectedSpace) {
        var libraries = spaces.searchSpaces(actor, selectedSpace);
        Set<Long> readable = new HashSet<>();
        Set<Long> managed = new HashSet<>();
        Set<Long> explicit = new HashSet<>();
        var scope = new SearchScope(actor.userId(), readable, managed, explicit);
        if (libraries.isEmpty()) return scope;
        var configured = new HashSet<>(nodes.configuredSpaces(libraries.stream().map(SpaceView::id).toList()));
        Map<Long, List<Grant>> defaults = configured.isEmpty() ? Map.of()
                : nodes.spaceDefaults(configured).stream().collect(Collectors.groupingBy(KbStore.SpaceGrant::spaceId,
                        Collectors.mapping(KbStore.SpaceGrant::grant, Collectors.toList())));
        Instant now = Instant.now();
        for (var space : libraries) {
            var rules = configured.contains(space.id()) ? defaults.getOrDefault(space.id(), List.of()) : null;
            if (!has(rootActions(space, rules, actor, now), Action.VIEW)) continue;
            readable.add(space.id());
            if (space.canManage()) managed.add(space.id());
        }
        var restricted = new HashSet<>(readable);
        restricted.removeAll(managed);
        if (!restricted.isEmpty()) {
            for (var entry : nodes.explicitGrants(restricted)) {
                if (has(entry.grant().actions(), Action.VIEW) && KbAuthorization.matches(actor, entry.grant(), now)) {
                    explicit.add(entry.nodeId());
                }
            }
        }
        return scope;
    }

    public NodeView get(Principal actor, long id) {
        Tree tree = pathFor(actor, id);
        return view(tree.items().get(id), requireAction(tree, id, Action.VIEW));
    }

    public Node require(Principal actor, long id, Action action) {
        Tree tree = pathFor(actor, id);
        requireAction(tree, id, action);
        return tree.items().get(id);
    }

    public Node requireLocked(Principal actor, long id, Action action) {
        Tree tree = lockedTree(actor, id);
        requireAction(tree, id, action);
        return tree.items().get(id);
    }

    public void requireDestination(Principal actor, long spaceId, Long parentId, Action action) {
        requirePlacement(treeFor(actor, spaceId), parentId, action);
    }

    public void requireRecycledAction(Principal actor, long spaceId, long id, Action action) {
        Tree tree = treeFor(actor, spaceId);
        Node node = tree.items().get(id);
        if (node == null || node.recycledAt() == null || !has(tree.actions(id, true), action)) {
            throw exception(NOT_FOUND);
        }
    }

    public Set<Long> manageableRecycledNodes(Principal actor, long spaceId) {
        Tree tree = treeFor(actor, spaceId);
        return tree.items().values().stream().filter(node -> node.recycledAt() != null)
                .filter(node -> has(tree.actions(node.id(), true), Action.DELETE))
                .map(Node::id).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public List<MoveSpace> moveSpaces(Principal actor, long id) {
        Node node = require(actor, id, Action.MOVE);
        SpaceView source = spaces.get(actor, node.spaceId());
        return spaces.list(actor).stream().filter(target -> target.id() == source.id()
                        || target.orgId() == source.orgId() && actor.organizations().contains(source.orgId()))
                .map(target -> new MoveSpace(target.id(), target.name())).toList();
    }

    /** Create a folder under the live, authorized target. Documents use the same internal insertion path. */
    @Transactional(rollbackFor = Exception.class)
    public long createFolder(Principal actor, Create input) {
        return createNode(actor, input, NodeType.FOLDER);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long createNode(Principal actor, Create input, NodeType type) {
        lockSpace(input.spaceId());
        Tree tree = treeFor(actor, input.spaceId());
        requirePlacement(tree, input.parentId(), Action.UPLOAD);
        Node previous = nodes.findRequest(input.spaceId(), actor.userId(), input.requestId());
        if (previous != null) {
            if (!Objects.equals(previous.parentId(), input.parentId()) || previous.type() != type
                    || !previous.title().equals(input.title().trim())) {
                throw exception(CONFLICT);
            }
            requireAction(tree, previous.id(), Action.VIEW);
            return previous.id();
        }
        try {
            long id = nodes.insert(input.spaceId(), input.parentId(), type, input.title().trim(), actor.userId(), input.requestId());
            audit(actor, input.spaceId(), id, "NODE_CREATED");
            return id;
        } catch (DuplicateKeyException conflict) {
            throw invalidParamException("此目录已有同名文件夹");
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void rename(Principal actor, long id, Rename input) {
        Tree tree = lockedTree(actor, id);
        Node node = requireVersion(tree, id, input.revision(), Action.EDIT);
        if (node.type() != NodeType.FOLDER) {
            throw invalidParamException("请通过文档编辑保存标题");
        }
        try {
            nodes.rename(node.id(), input.title().trim());
        } catch (DuplicateKeyException conflict) {
            throw invalidParamException("此目录已有同名文件夹");
        }
        audit(actor, node.spaceId(), id, "NODE_RENAMED");
    }

    public record Reorder(@Positive long revision, @Positive long anchorId, boolean before) {
    }

    @Transactional(rollbackFor = Exception.class)
    public void reorder(Principal actor, long id, Reorder input) {
        Tree tree = lockedTree(actor, id);
        Node moved = requireVersion(tree, id, input.revision(), Action.MOVE);
        requirePlacement(tree, moved.parentId(), Action.MOVE);
        requireAction(tree, input.anchorId(), Action.VIEW);
        Node anchor = tree.items().get(input.anchorId());
        if (id == anchor.id() || !Objects.equals(moved.parentId(), anchor.parentId())) {
            throw invalidParamException("只能调整同级节点的顺序");
        }

        var order = tree.items().values().stream()
                .filter(node -> node.recycledAt() == null && node.id() != id
                        && Objects.equals(node.parentId(), moved.parentId()))
                .sorted(KbNodeStore.DISPLAY_ORDER).map(Node::id)
                .collect(Collectors.toCollection(ArrayList::new));
        int anchorIndex = order.indexOf(anchor.id());
        order.add(input.before() ? anchorIndex : anchorIndex + 1, id);
        nodes.reorderSiblings(order, id);
        audit(actor, moved.spaceId(), id, "NODE_REORDERED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void move(Principal actor, long id, Move input) {
        Node initial = located(id);
        long sourceId = initial.spaceId();
        long targetId = input.spaceId();
        lockSpace(Math.min(sourceId, targetId));
        if (sourceId != targetId) {
            lockSpace(Math.max(sourceId, targetId));
        }
        MovePlan plan = planMove(actor, id, sourceId, input);
        if (input.expectedVersion() != null && !input.expectedVersion().equals(plan.version(id, input.parentId()))) {
            throw exception(CONFLICT);
        }
        Node node = plan.source().items().get(id);
        Set<Long> descendants = plan.descendants();
        try {
            nodes.move(node.id(), targetId, input.parentId(), sourceId == targetId ? List.of() : descendants);
        } catch (DuplicateKeyException conflict) {
            throw invalidParamException("目标目录存在同名文件夹或冲突的创建记录");
        } catch (org.springframework.dao.DataIntegrityViolationException conflict) {
            if (conflict.getMostSpecificCause().getMessage().contains("kb_target_attribute_conflict")) {
                throw invalidParamException("目标库的属性类型、选项或必填项与移动内容不兼容");
            }
            throw conflict;
        }
        audit(actor, sourceId, id, "NODE_MOVED");
        if (sourceId != targetId) {
            audit(actor, targetId, id, "NODE_MOVED_IN");
        }
    }

    record MovePlan(Tree source, Tree target, Set<Long> descendants) {
        // 预览和保存间，两库、两侧路径或子树发生变化时需重新确认。
        String version(long id, Long parentId) {
            var state = new StringBuilder();
            appendPath(state, source, id);
            appendPath(state, target, parentId);
            descendants.stream().sorted().forEach(child -> state.append('/').append(child).append(':')
                    .append(source.items().get(child).revision()));
            return DigestUtil.sha256Hex(state.toString());
        }

        private static void appendPath(StringBuilder state, Tree tree, Long id) {
            state.append('|').append(tree.space().id()).append(':').append(tree.space().revision());
            if (id != null) tree.path(id).forEach(node -> state.append('/').append(node.id())
                    .append(':').append(node.revision()));
        }
    }

    MovePlan planMove(Principal actor, long id, long sourceId, Move input) {
        long targetId = input.spaceId();
        Tree source = treeFor(actor, sourceId);
        Node node = requireVersion(source, id, input.revision(), Action.MOVE);
        Tree target = sourceId == targetId ? source : treeFor(actor, targetId);
        requirePlacement(target, input.parentId(), Action.MOVE);
        if (sourceId != targetId && (source.space().orgId() != target.space().orgId()
                || !actor.organizations().contains(source.space().orgId()))) {
            throw invalidParamException("不允许跨知识库或跨组织移动");
        }
        Set<Long> descendants = descendants(source, id);
        if (input.parentId() != null && (input.parentId() == id || descendants.contains(input.parentId()))) {
            throw invalidParamException("不能移动到自身或下级节点");
        }
        if (sourceId != targetId) {
            Set<Long> subtree = new HashSet<>(descendants);
            subtree.add(node.id());
            validateCrossSpaceGrants(source, target, subtree);
        }
        descendants.stream().filter(child -> source.items().get(child).recycledAt() == null)
                .forEach(child -> requireAction(source, child, Action.MOVE));
        return new MovePlan(source, target, descendants);
    }

    private void validateCrossSpaceGrants(Tree source, Tree target, Set<Long> subtree) {
        if (target.space().visibility() == Visibility.INTERNAL) {
            return;
        }
        List<Grant> library = store.grants(target.space().id());
        var admins = store.admins(target.space().id());
        Map<Long, Boolean> admittedUsers = new HashMap<>();
        Set<Grant> admitted = new HashSet<>(library.stream()
                .filter(grant -> has(grant.actions(), Action.DISCOVER)
                        && (grant.expiresAt() == null || grant.expiresAt().isAfter(target.now()))).toList());
        Predicate<Grant> accepted = grant -> {
            if (grant.subjectType() == SubjectType.USER) {
                return admittedUsers.computeIfAbsent(grant.subjectId(), user ->
                        spaces.canReceiveContent(target.space(), user, admins.contains(user), library, target.now()));
            }
            return admitted.stream().anyMatch(entry -> grant.subjectType() == entry.subjectType()
                    && grant.subjectId() == entry.subjectId()
                    && (!grant.includeDescendants() || entry.includeDescendants()));
        };
        List<Long> conflicts = subtree.stream().filter(id -> source.grants().getOrDefault(id, List.of()).stream()
                .anyMatch(accepted.negate())).sorted().toList();
        if (!conflicts.isEmpty()) {
            throw invalidParamException("目标库无法接纳显式授权，先处理节点 {}", conflicts);
        }
    }

    public record RecycleImpact(int folders, int documents) {
    }

    public RecycleImpact recycleImpact(Principal actor, long id, long revision) {
        var items = recyclableItems(treeFor(actor, located(id).spaceId()), id, revision);
        int folders = (int) items.stream().filter(item -> item.type() == NodeType.FOLDER).count();
        return new RecycleImpact(folders, items.size() - folders);
    }

    @Transactional(rollbackFor = Exception.class)
    public void recycle(Principal actor, long id, long revision, Integer expectedCount) {
        Tree tree = lockedTree(actor, id);
        var items = recyclableItems(tree, id, revision);
        if (expectedCount != null && expectedCount != items.size()) {
            throw invalidParamException("节点内容已变化，请重新确认删除范围");
        }
        nodes.recycle(id, items.stream().map(Node::id).toList());
        audit(actor, tree.space().id(), id, "NODE_RECYCLED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void recycle(Principal actor, long id, long revision) {
        recycle(actor, id, revision, null);
    }

    private List<Node> recyclableItems(Tree tree, long id, long revision) {
        Node root = requireVersion(tree, id, revision, Action.DELETE);
        var items = new ArrayList<Node>();
        items.add(root);
        for (long childId : descendants(tree, id)) {
            Node child = tree.items().get(childId);
            if (child.recycledAt() != null) continue;
            requireAction(tree, childId, Action.DELETE);
            items.add(child);
        }
        return items;
    }

    public AclView acl(Principal actor, long id) {
        Node node = located(id);
        Tree tree = treeFor(actor, node.spaceId());
        requireAction(tree, id, Action.GRANT);
        Long inheritedFrom = tree.inheritedFrom(id);
        return new AclView(node.aclMode(), inheritedFrom, grantInputs(currentAcl(tree, node)));
    }

    List<Grant> currentAcl(Tree tree, Node node) {
        return node.aclMode() == AclMode.EXPLICIT ? tree.grants().getOrDefault(node.id(), List.of())
                : inheritedAcl(tree, tree.inheritedFrom(node.id()));
    }

    @Transactional(rollbackFor = Exception.class)
    public void updateAcl(Principal actor, long id, UpdateAcl input) {
        Tree tree = lockedTree(actor, id);
        Node node = requireVersion(tree, id, input.revision(), Action.GRANT);
        if (input.revokePublicLinks() && !tree.space().canManage()) {
            throw exception(FORBIDDEN);
        }
        if (input.revokePublicLinks() && input.mode() == node.aclMode() && input.grants() == null) {
            revokeSubtreeShares(actor, node);
            return;
        }
        List<Grant> grants;
        if (input.mode() == AclMode.INHERIT) {
            if (input.grants() != null && !input.grants().isEmpty()) {
                throw invalidParamException("恢复继承时不能保存独立权限");
            }
            grants = List.of();
        } else if (input.grants() == null && node.aclMode() == AclMode.INHERIT) {
            grants = inheritedAcl(tree, tree.inheritedFrom(id));
        } else if (input.grants() != null) {
            grants = spaces.validateNodeGrants(input.grants());
            assertDelegable(grants, tree.actions(id));
            List<Grant> source = currentAcl(tree, node);
            spaces.checkContentGrants(tree.space(), source, grants, tree.now());
            if (input.retainVisitor()) {
                grants = new ArrayList<>(grants);
                grants.addAll(source.stream().filter(grant -> grant.subjectType() == SubjectType.SPACE_VISITOR).toList());
            }
        } else {
            throw invalidParamException("请提交节点授权");
        }
        nodes.replaceAcl(id, input.mode(), grants);
        if (input.revokePublicLinks()) {
            revokeSubtreeShares(actor, node);
        }
        audit(actor, node.spaceId(), id, "NODE_ACL_UPDATED");
    }

    private void revokeSubtreeShares(Principal actor, Node node) {
        int revoked = store.revokePublicSharesInSubtree(node.spaceId(), node.id(), actor.userId());
        if (revoked > 0) {
            audit(actor, node.spaceId(), node.id(), "PUBLIC_SHARES_REVOKED_" + revoked);
        }
    }

    public List<GrantInput> defaultAcl(Principal actor, long spaceId) {
        return defaultSettings(actor, spaceId).grants();
    }

    public AclView defaultSettings(Principal actor, long spaceId) {
        SpaceView space = spaces.get(actor, spaceId);
        if (!space.canManage()) throw exception(FORBIDDEN);
        List<Grant> defaults = nodes.defaults(spaceId);
        var tree = new Tree(space, Map.of(), Map.of(), defaults, Instant.now(), actor, Set.of());
        return new AclView(defaults == null ? AclMode.INHERIT : AclMode.EXPLICIT, null,
                grantInputs(inheritedAcl(tree, null)));
    }

    @Transactional(rollbackFor = Exception.class)
    public void inheritDefaultAcl(Principal actor, long spaceId, long revision, boolean revokePublicLinks) {
        lockSpace(spaceId);
        SpaceView space = spaces.get(actor, spaceId);
        if (!space.canManage()) throw exception(FORBIDDEN);
        if (space.revision() != revision) throw exception(CONFLICT);
        nodes.replaceDefaultAcl(spaceId, null);
        if (revokePublicLinks) spaces.revokePublicLinks(actor, spaceId);
        store.audit(actor.userId(), auditOrg(actor), spaceId, "SPACE_DEFAULT_ACL_INHERITED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void setDefaultAcl(Principal actor, long spaceId, long revision, List<GrantInput> input,
                              boolean revokePublicLinks) {
        lockSpace(spaceId);
        Tree tree = treeFor(actor, spaceId);
        if (!tree.space().canManage()) {
            throw exception(FORBIDDEN);
        }
        if (tree.space().revision() != revision) {
            throw exception(CONFLICT);
        }
        if (input == null) {
            if (!revokePublicLinks) throw invalidParamException("请提交默认授权");
            spaces.revokePublicLinks(actor, spaceId);
            return;
        }
        List<Grant> grants = spaces.validateNodeGrants(input);
        assertDelegable(grants, Action.mask(tree.space().actions()));
        spaces.checkContentGrants(tree.space(), inheritedAcl(tree, null), grants, tree.now());
        nodes.replaceDefaultAcl(spaceId, grants);
        if (revokePublicLinks) {
            spaces.revokePublicLinks(actor, spaceId);
        }
        store.audit(actor.userId(), auditOrg(actor), spaceId, "SPACE_DEFAULT_ACL_UPDATED");
    }

    private List<Grant> inheritedAcl(Tree tree, Long inheritsFrom) {
        if (inheritsFrom != null) {
            return tree.grants().getOrDefault(inheritsFrom, List.of());
        }
        var grants = new ArrayList<>(tree.defaults() == null
                ? store.grants(tree.space().id()) : tree.defaults());
        if (tree.space().visibility() == Visibility.INTERNAL) {
            grants.add(new Grant(SubjectType.SPACE_VISITOR, 0, false, PUBLIC_DEFAULT, null));
        }
        return grants;
    }

    static List<GrantInput> grantInputs(List<Grant> grants) {
        return grants.stream().map(grant -> new GrantInput(grant.subjectType(), grant.subjectId(),
                grant.includeDescendants(), Action.fromMask(grant.actions()), grant.expiresAt())).toList();
    }

    private void assertDelegable(List<Grant> grants, long allowed) {
        if (grants.stream().anyMatch(grant -> (grant.actions() & ~allowed) != 0)) {
            throw invalidParamException("不能授予超出自身的权限");
        }
    }

    // 单篇访问仍由 Tree 逐级判权，仅缩小读取的数据范围。涉及子树和锁的操作继续使用整棵树。
    private Tree pathFor(Principal actor, long id) {
        return pathFor(actor, id, false);
    }

    Tree pathFor(Principal actor, long id, boolean includeAdminGrants) {
        var items = nodes.ancestors(id).stream().collect(Collectors.toMap(Node::id, node -> node));
        Node target = items.get(id);
        if (target == null || target.recycledAt() != null) throw exception(NOT_FOUND);
        SpaceView space = spaces.get(actor, target.spaceId());
        var explicit = items.values().stream().filter(n -> n.aclMode() == AclMode.EXPLICIT).map(Node::id).toList();
        Map<Long, List<Grant>> grants = explicit.isEmpty() || space.canManage() && !includeAdminGrants ? Map.of()
                : nodes.pathGrants(explicit).stream().collect(Collectors.groupingBy(KbNodeStore.NodeGrant::nodeId,
                        Collectors.mapping(KbNodeStore.NodeGrant::grant, Collectors.toList())));
        Set<Long> drafts = items.values().stream().anyMatch(Node::draft)
                ? new HashSet<>(nodes.sharedDrafts(space.id(), actor.userId())) : Set.of();
        return new Tree(space, items, grants, nodes.defaults(space.id()), Instant.now(), actor, drafts);
    }

    Tree treeFor(Principal actor, long spaceId) {
        SpaceView space = spaces.get(actor, spaceId);
        var items = nodes.list(spaceId).stream().collect(Collectors.toMap(Node::id, node -> node));
        var entries = nodes.listGrants(spaceId).stream().collect(Collectors.groupingBy(KbNodeStore.NodeGrant::nodeId,
                Collectors.mapping(KbNodeStore.NodeGrant::grant, Collectors.toList())));
        return new Tree(space, items, entries, nodes.defaults(spaceId), Instant.now(), actor,
                new HashSet<>(nodes.sharedDrafts(spaceId, actor.userId())));
    }

    private Tree lockedTree(Principal actor, long id) {
        Node initial = located(id);
        lockSpace(initial.spaceId());
        return treeFor(actor, initial.spaceId());
    }

    private void lockSpace(long id) {
        KbStore.Space space = store.space(id, true);
        if (space == null) {
            throw exception(NOT_FOUND);
        }
        if (store.organizations().stream().noneMatch(org -> org.id() == space.orgId())) {
            throw exception(FORBIDDEN);
        }
    }

    Node located(long id) {
        Node node = nodes.find(id);
        if (node == null || node.recycledAt() != null) {
            throw exception(NOT_FOUND);
        }
        return node;
    }

    private Node requireVersion(Tree tree, long id, long revision, Action action) {
        requireAction(tree, id, action);
        Node node = tree.items().get(id);
        if (node.revision() != revision) {
            throw exception(CONFLICT);
        }
        return node;
    }

    long requireAction(Tree tree, long id, Action action) {
        long allowed = tree.actions(id);
        if (!has(allowed, Action.VIEW)) {
            throw exception(NOT_FOUND);
        }
        if (!has(allowed, action)) {
            throw exception(FORBIDDEN);
        }
        return allowed;
    }

    private void requirePlacement(Tree tree, Long id, Action action) {
        if (id != null) {
            requireAction(tree, id, action);
            if (tree.items().get(id).draft()) {
                throw invalidParamException("请先发布父文档，再添加子节点");
            }
        } else if (!has(tree.rootActions(), Action.VIEW) || !has(tree.rootActions(), action)) {
            throw exception(FORBIDDEN);
        }
    }

    private Set<Long> descendants(Tree tree, long rootId) {
        Map<Long, List<Node>> children = tree.items().values().stream().filter(node -> node.parentId() != null)
                .collect(Collectors.groupingBy(Node::parentId));
        Set<Long> descendants = new HashSet<>();
        var pending = new ArrayDeque<Node>(children.getOrDefault(rootId, List.of()));
        while (!pending.isEmpty()) {
            Node node = pending.removeFirst();
            if (descendants.add(node.id())) {
                pending.addAll(children.getOrDefault(node.id(), List.of()));
            }
        }
        return descendants;
    }

    private NodeView view(Node node, long actions) {
        return node == null || !has(actions, Action.VIEW) ? null : new NodeView(node.id(), node.spaceId(), node.parentId(),
                node.type(), node.title(), node.aclMode(), node.revision(), Action.fromMask(actions), node.draft(), node.sortOrder());
    }

    private static boolean has(long actions, Action action) {
        return (actions & action.bit()) != 0;
    }

    private Long auditOrg(Principal actor) {
        return actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null;
    }

    private void audit(Principal actor, long spaceId, long nodeId, String action) {
        store.auditNode(actor.userId(), auditOrg(actor), spaceId, nodeId, action);
    }
}
