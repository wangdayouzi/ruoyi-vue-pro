package cn.iocoder.yudao.module.kb.interaction;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.interaction.KbInteractionService.Kind;
import cn.iocoder.yudao.module.kb.interaction.KbPersonalStore.Target;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;

@Service
@RequiredArgsConstructor
public class KbPersonalService {
    private final KbPersonalStore records;
    private final KbSpaceService spaces;
    private final KbNodeService nodes;

    public enum ItemType { SPACE, FOLDER, DOCUMENT }

    public record Item(long id, long spaceId, ItemType type, String title, OffsetDateTime time) {
    }

    public PageResult<Item> page(Principal actor, Kind kind, ItemType type, int pageNo, int pageSize) {
        return page(actor, kind, type, pageNo, pageSize, null, null);
    }

    public PageResult<Item> page(Principal actor, Kind kind, ItemType type, int pageNo, int pageSize,
                                Long spaceId, String keyword) {
        var visibleSpaces = spaces.list(actor).stream().filter(space -> space.actions().contains(Action.VIEW))
                .collect(Collectors.toMap(KbSpaceService.SpaceView::id, Function.identity()));
        Map<Long, Map<Long, KbNodeService.NodeView>> visibleNodes = new HashMap<>();
        var page = new ArrayList<Item>();
        long total = 0;
        long offset = (long) (pageNo - 1) * pageSize;
        for (var row : records.list(actor.userId(), kind)) {
            if (spaceId != null && spaceId != row.spaceId()) continue;
            var space = visibleSpaces.get(row.spaceId());
            if (space == null) continue;
            Item item;
            if (row.target() == Target.SPACE) {
                item = new Item(space.id(), space.id(), ItemType.SPACE, space.name(), row.time());
            } else {
                if (type == ItemType.SPACE) continue;
                var node = visibleNodes.computeIfAbsent(row.spaceId(), id -> visibleNodes(actor, id)).get(row.id());
                if (node == null) continue;
                item = new Item(node.id(), node.spaceId(), ItemType.valueOf(node.type().name()), node.title(), row.time());
            }
            if (type != null && item.type() != type) continue;
            if (keyword != null && !item.title().toLowerCase(java.util.Locale.ROOT)
                    .contains(keyword.trim().toLowerCase(java.util.Locale.ROOT))) continue;
            if (total++ >= offset && page.size() < pageSize) page.add(item);
        }
        return new PageResult<>(page, total);
    }

    private Map<Long, KbNodeService.NodeView> visibleNodes(Principal actor, long spaceId) {
        try {
            return nodes.tree(actor, spaceId).nodes().stream()
                    .collect(Collectors.toMap(KbNodeService.NodeView::id, Function.identity()));
        } catch (ServiceException denied) {
            if (denied.getCode() != 404 && denied.getCode() != 403) throw denied;
            return Map.of();
        }
    }

    public boolean favorite(Principal actor, Target target, long id) {
        requireView(actor, target, id, false);
        return records.exists(actor.userId(), target, id, Kind.FAVORITE);
    }

    @Transactional(rollbackFor = Exception.class)
    public void mark(Principal actor, Target target, long id, Kind kind, boolean selected) {
        if (selected) requireView(actor, target, id, true);
        records.mark(actor.userId(), target, id, kind, selected);
    }

    private void requireView(Principal actor, Target target, long id, boolean lock) {
        if (target == Target.SPACE) {
            if (!spaces.get(actor, id).actions().contains(Action.VIEW)) throw exception(NOT_FOUND);
        } else if (lock) {
            nodes.requireLocked(actor, id, Action.VIEW);
        } else {
            nodes.require(actor, id, Action.VIEW);
        }
    }
}

