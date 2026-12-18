package cn.iocoder.yudao.module.kb.interaction;

import cn.iocoder.yudao.module.kb.dal.postgresql.KbInteractionMapper;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.NodeType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;

@Service
@RequiredArgsConstructor
public class KbInteractionService {

    public enum Kind { FAVORITE, RECENT }

    public record Comment(long id, Long parentId, long authorId, String authorName,
                          String body, Instant createdAt, boolean deleted) {
    }

    public record AddComment(@Positive Long parentId, @NotBlank @Size(max = 2000) String body) {
    }

    public record Interactions(List<Comment> comments, long likeCount, boolean liked, boolean favorite) {
    }

    private final KbInteractionMapper mapper;
    private final KbNodeService nodes;
    private final KbStore store;

    public Interactions get(Principal actor, long id) {
        requireDocument(actor, id, Action.VIEW, false);
        List<Comment> comments = mapper.comments(id);
        long likes = mapper.likeCount(id);
        boolean liked = mapper.isLiked(id, actor.userId());
        boolean favorite = mapper.isFavorite(id, actor.userId());
        return new Interactions(comments, likes, liked, favorite);
    }

    @Transactional(rollbackFor = Exception.class)
    public long addComment(Principal actor, long id, AddComment input) {
        var node = requireDocument(actor, id, Action.COMMENT, true);
        if (input.parentId() != null && !mapper.hasParent(id, input.parentId())) {
            throw exception(NOT_FOUND);
        }
        long comment = mapper.addComment(id, input.parentId(), actor.userId(), input.body().trim());
        audit(actor, node.spaceId(), id, "COMMENT_ADDED");
        return comment;
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteComment(Principal actor, long id, long commentId) {
        var node = requireDocument(actor, id, Action.VIEW, true);
        Long owner = mapper.commentOwner(id, commentId);
        if (owner == null) throw exception(NOT_FOUND);
        if (owner != actor.userId() && !nodes.get(actor, id).actions().contains(Action.GRANT)) {
            throw exception(FORBIDDEN);
        }
        mapper.deleteComment(commentId);
        audit(actor, node.spaceId(), id, "COMMENT_REMOVED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void like(Principal actor, long id, boolean selected) {
        var node = requireDocument(actor, id, Action.COMMENT, true);
        if (selected) {
            mapper.addLike(id, actor.userId());
        } else {
            mapper.removeLike(id, actor.userId());
        }
        audit(actor, node.spaceId(), id, selected ? "DOCUMENT_LIKED" : "DOCUMENT_UNLIKED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void personal(Principal actor, long id, Kind kind, boolean selected) {
        var node = requireDocument(actor, id, Action.VIEW, true);
        if (selected) {
            mapper.markPersonal(id, actor.userId(), kind.name());
        } else {
            mapper.unmarkPersonal(id, actor.userId(), kind.name());
        }
        audit(actor, node.spaceId(), id, selected ? kind.name() + "_SAVED" : kind.name() + "_REMOVED");
    }

    public List<KbNodeService.NodeView> personal(Principal actor, Kind kind) {
        var list = new ArrayList<KbNodeService.NodeView>();
        List<Long> ids = mapper.personal(actor.userId(), kind.name());
        for (long id : ids) {
            try {
                list.add(nodes.get(actor, id));
            } catch (ServiceException denied) {
                if (denied.getCode() != 404 && denied.getCode() != 403) throw denied;
            }
        }
        return list;
    }

    private cn.iocoder.yudao.module.kb.node.KbNodeStore.Node requireDocument(
            Principal actor, long id, Action action, boolean lock) {
        var node = lock ? nodes.requireLocked(actor, id, action) : nodes.require(actor, id, action);
        if (node.type() != NodeType.DOCUMENT) throw exception(NOT_FOUND);
        return node;
    }

    private void audit(Principal actor, long spaceId, long id, String action) {
        Long org = actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null;
        store.auditNode(actor.userId(), org, spaceId, id, action);
    }
}
