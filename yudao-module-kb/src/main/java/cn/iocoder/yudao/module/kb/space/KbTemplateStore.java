package cn.iocoder.yudao.module.kb.space;

import cn.iocoder.yudao.module.kb.dal.postgresql.KbTemplateMapper;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@RequiredArgsConstructor
public class KbTemplateStore {
    private final KbTemplateMapper mapper;

    public record Template(long id, String name, String description, boolean enabled, int sortOrder, String cover) {
    }

    public record Stored(Template template, String configuration) {
    }

    public List<Template> list(long orgId, boolean onlyEnabled) {
        return mapper.list(orgId, onlyEnabled);
    }

    public Stored get(long orgId, long id, boolean lock) {
        var row = mapper.get(orgId, id, lock);
        return row == null ? null : new Stored(new Template(row.id(), row.name(), row.description(),
                row.enabled(), row.sortOrder(), row.cover()), row.configuration());
    }

    public long insert(long orgId, Template input, String configuration, long actorId) {
        return mapper.insert(orgId, input.name(), configuration,
                actorId, input.description(), input.enabled(), input.sortOrder(), input.cover());
    }

    public void update(long orgId, Template input, String configuration) {
        mapper.update(input.name(), configuration, input.description(),
                input.enabled(), input.sortOrder(), input.cover(), orgId, input.id());
    }

    public boolean rename(long orgId, long id, String name) {
        return mapper.rename(name, id, orgId) > 0;
    }

    public boolean delete(long orgId, long id) {
        return mapper.delete(id, orgId) > 0;
    }

    public long insert(long orgId, String name, String configuration, long actorId) {
        return mapper.insertBasic(orgId, name, configuration, actorId);
    }

    public boolean wasApplied(long spaceId, long templateId) {
        return Boolean.TRUE.equals(mapper.wasApplied(spaceId, templateId));
    }

    public void recordApplication(long spaceId, long templateId) {
        mapper.recordApplication(spaceId, templateId);
    }
}
