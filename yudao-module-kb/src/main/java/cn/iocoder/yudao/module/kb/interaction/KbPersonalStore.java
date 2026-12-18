package cn.iocoder.yudao.module.kb.interaction;

import cn.iocoder.yudao.module.kb.dal.postgresql.KbPersonalMapper;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class KbPersonalStore {
    private final KbPersonalMapper mapper;

    public enum Target { SPACE, NODE }

    public record Entry(Target target, long id, long spaceId, OffsetDateTime time) {}

    public boolean exists(long userId, Target target, long id, KbInteractionService.Kind kind) {
        return target == Target.SPACE ? mapper.hasSpace(userId, kind.name(), id)
                : mapper.hasNode(userId, kind.name(), id);
    }

    public void mark(long userId, Target target, long id, KbInteractionService.Kind kind, boolean selected) {
        if (target == Target.SPACE) {
            if (selected) mapper.markSpace(userId, kind.name(), id);
            else mapper.unmarkSpace(userId, kind.name(), id);
        } else {
            if (selected) mapper.markNode(userId, kind.name(), id);
            else mapper.unmarkNode(userId, kind.name(), id);
        }
    }

    public List<Entry> list(long userId, KbInteractionService.Kind kind) {
        return mapper.list(userId, kind.name());
    }
}

