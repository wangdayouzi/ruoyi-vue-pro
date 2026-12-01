package cn.iocoder.yudao.module.kb.space;

import cn.iocoder.yudao.module.kb.framework.KbStore.Cover;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@RequiredArgsConstructor
public class KbTemplateStore {
    private final JdbcTemplate jdbc;
    private static final RowMapper<Template> TEMPLATE = (row, index) -> new Template(row.getLong("id"),
            row.getString("name"), row.getString("description"), row.getBoolean("enabled"),
            row.getInt("sort_order"), Cover.valueOf(row.getString("cover")));

    public record Template(long id, String name, String description, boolean enabled, int sortOrder, Cover cover) {
    }

    public record Stored(Template template, String configuration) {
    }

    public List<Template> list(long orgId, boolean onlyEnabled) {
        return jdbc.query("SELECT * FROM kb_template WHERE org_id=? AND (NOT ? OR enabled) ORDER BY sort_order,id",
                TEMPLATE, orgId, onlyEnabled);
    }

    public Stored get(long orgId, long id, boolean lock) {
        String sql = "SELECT * FROM kb_template WHERE org_id=? AND id=?" + (lock ? " FOR UPDATE" : "");
        return jdbc.query(sql, (row, index) -> new Stored(TEMPLATE.mapRow(row, index),
                row.getString("configuration")), orgId, id).stream().findFirst().orElse(null);
    }

    public long insert(long orgId, Template input, String configuration, long actorId) {
        return jdbc.queryForObject("""
                INSERT INTO kb_template(org_id,name,configuration,created_by,description,enabled,sort_order,cover)
                VALUES (?,?,?,?,?,?,?,?) RETURNING id
                """, Long.class, orgId, input.name(), configuration, actorId, input.description(),
                input.enabled(), input.sortOrder(), input.cover().name());
    }

    public void update(long orgId, Template input, String configuration) {
        jdbc.update("""
                UPDATE kb_template SET name=?,configuration=?,description=?,enabled=?,sort_order=?,cover=?
                WHERE org_id=? AND id=?
                """, input.name(), configuration, input.description(), input.enabled(), input.sortOrder(),
                input.cover().name(), orgId, input.id());
    }

    public boolean rename(long orgId, long id, String name) {
        return jdbc.update("UPDATE kb_template SET name=? WHERE id=? AND org_id=?", name, id, orgId) > 0;
    }

    public boolean delete(long orgId, long id) {
        return jdbc.update("DELETE FROM kb_template WHERE id=? AND org_id=?", id, orgId) > 0;
    }

    public long insert(long orgId, String name, String configuration, long actorId) {
        return jdbc.queryForObject("""
                INSERT INTO kb_template(org_id,name,configuration,created_by) VALUES (?,?,?,?) RETURNING id
                """, Long.class, orgId, name, configuration, actorId);
    }


    public boolean wasApplied(long spaceId, long templateId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM kb_template_application WHERE space_id=? AND template_id=?)
                """, Boolean.class, spaceId, templateId));
    }

    public void recordApplication(long spaceId, long templateId) {
        jdbc.update("INSERT INTO kb_template_application(space_id,template_id) VALUES (?,?)", spaceId, templateId);
    }
}
