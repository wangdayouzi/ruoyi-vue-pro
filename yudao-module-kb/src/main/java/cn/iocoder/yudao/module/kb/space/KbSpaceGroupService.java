package cn.iocoder.yudao.module.kb.space;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbSpaceGroupMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class KbSpaceGroupService {
    private final KbSpaceGroupMapper groups;
    private final KbSpaceService spaces;
    private final TransactionTemplate transactions;

    public record Group(long id, String name, List<Long> spaceIds) {}

    public List<Group> list(Principal actor) {
        Set<Long> readable = readable(actor);
        var result = new LinkedHashMap<Long, Group>();
        for (var row : groups.list(actor.userId())) {
            Group group = result.computeIfAbsent(row.id(), id -> new Group(id, row.name(), new ArrayList<>()));
            if (row.spaceId() != null && readable.contains(row.spaceId())) {
                group.spaceIds().add(row.spaceId());
            }
        }
        return List.copyOf(result.values());
    }

    public long save(Principal actor, Long id, String name, Set<Long> spaceIds) {
        try {
            return transactions.execute(status -> {
                if (!readable(actor).containsAll(spaceIds)) throw exception(NOT_FOUND);
                long groupId;
                if (id == null) {
                    groupId = groups.create(actor.userId(), name.trim());
                } else {
                    if (groups.rename(actor.userId(), id, name.trim()) == 0) throw exception(NOT_FOUND);
                    groupId = id;
                    groups.clearItems(groupId);
                }
                if (!spaceIds.isEmpty()) groups.addItems(groupId, spaceIds);
                return groupId;
            });
        } catch (DuplicateKeyException duplicate) {
            throw invalidParamException("分组名称已存在");
        }
    }

    public void delete(Principal actor, long id) {
        if (groups.delete(actor.userId(), id) == 0) throw exception(NOT_FOUND);
    }

    private Set<Long> readable(Principal actor) {
        return spaces.list(actor).stream().filter(space -> space.actions().contains(Action.VIEW))
                .map(KbSpaceService.SpaceView::id).collect(Collectors.toUnmodifiableSet());
    }
}
