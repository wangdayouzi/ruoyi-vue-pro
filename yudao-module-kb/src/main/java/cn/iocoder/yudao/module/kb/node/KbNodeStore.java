package cn.iocoder.yudao.module.kb.node;

import cn.iocoder.yudao.module.kb.dal.postgresql.KbNodeMapper;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Grant;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class KbNodeStore {

    public enum NodeType { FOLDER, DOCUMENT }
    public enum AclMode { INHERIT, EXPLICIT }

    public record Node(long id, long spaceId, Long parentId, NodeType type, String title,
                       AclMode aclMode, long revision, long createdBy, Instant createdAt, Instant recycledAt, boolean draft, Integer sortOrder) {
        Node withPlacement(long targetSpace, Long parent, AclMode mode) {
            return new Node(id, targetSpace, parent, type, title, mode, revision, createdBy, createdAt, recycledAt,
                    draft, sortOrder);
        }
    }

    public static final Comparator<Node> DISPLAY_ORDER = Comparator
            .comparing(Node::sortOrder, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Node::type, Comparator.reverseOrder())
            .thenComparing(Node::title)
            .thenComparingLong(Node::id);

    public record NodeGrant(long nodeId, Grant grant) {
    }

    private final KbNodeMapper mapper;

    public Node find(long id) {
        return mapper.find(id);
    }

    public List<Node> ancestors(long id) {
        return mapper.ancestors(id);
    }

    public List<NodeGrant> pathGrants(Collection<Long> ids) {
        return mapper.pathGrants(ids).stream().map(row -> new NodeGrant(row.resourceId(), row.grant())).toList();
    }

    public List<Long> configuredSpaces(Collection<Long> spaces) {
        return mapper.configuredSpaces(spaces);
    }

    public List<KbStore.SpaceGrant> spaceDefaults(Collection<Long> spaces) {
        return mapper.spaceDefaults(spaces).stream()
                .map(row -> new KbStore.SpaceGrant(row.resourceId(), row.grant())).toList();
    }

    public List<NodeGrant> explicitGrants(Collection<Long> spaces) {
        return mapper.explicitGrants(spaces).stream().map(row -> new NodeGrant(row.resourceId(), row.grant())).toList();
    }

    public List<Node> list(long spaceId) {
        return mapper.list(spaceId);
    }

    public List<NodeGrant> listGrants(long spaceId) {
        return mapper.listGrants(spaceId).stream().map(row -> new NodeGrant(row.resourceId(), row.grant())).toList();
    }

    public List<Long> sharedDrafts(long spaceId, long userId) {
        return mapper.sharedDrafts(spaceId, userId);
    }

    public List<Grant> defaults(long spaceId) {
        if (!Boolean.TRUE.equals(mapper.hasDefaults(spaceId))) {
            return null;
        }
        return mapper.defaults(spaceId);
    }

    public Node findRequest(long spaceId, long userId, UUID requestId) {
        return mapper.findRequest(spaceId, userId, requestId);
    }

    public long insert(long spaceId, Long parentId, NodeType type, String title, long userId, UUID requestId) {
        return mapper.insert(spaceId, parentId, type.name(), title, userId, requestId);
    }

    public void rename(long id, String title) {
        mapper.rename(title, id);
    }

    public void reorderSiblings(List<Long> order, Long movedId) {
        if (!order.isEmpty()) mapper.reorderSiblings(movedId, order);
    }

    public void move(long id, long targetSpace, Long targetParent, Collection<Long> descendants) {
        if (!descendants.isEmpty()) {
            mapper.moveDescendants(targetSpace, descendants);
        }
        mapper.move(targetSpace, targetParent, id);
    }

    public void recycle(long rootId, Collection<Long> ids) {
        mapper.recycle(rootId, ids);
    }

    public void replaceAcl(long nodeId, AclMode mode, List<Grant> grants) {
        mapper.clearAcl(nodeId);
        if (!grants.isEmpty()) mapper.addAcl(nodeId, grants);
        mapper.updateAclMode(mode.name(), nodeId);
    }

    public void replaceDefaultAcl(long spaceId, List<Grant> grants) {
        mapper.clearDefaults(spaceId);
        if (grants != null && !grants.isEmpty()) mapper.addDefaults(spaceId, grants);
        mapper.configureDefaults(spaceId, grants != null);
    }

}
