package cn.iocoder.yudao.module.kb.attribute;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@RequiredArgsConstructor
public class KbLabelStore {
    private final JdbcTemplate jdbc;

    public record Label(long id, String name, String color) {
    }

    public List<Label> list(long spaceId) {
        return jdbc.query("SELECT id,name,color FROM kb_label WHERE space_id=? ORDER BY name,id",
                (row, index) -> new Label(row.getLong(1), row.getString(2), row.getString(3)), spaceId);
    }

    public void insert(long spaceId, String name, String color) {
        jdbc.update("INSERT INTO kb_label(space_id,name,color) VALUES (?,?,?)", spaceId, name, color);
    }

    public boolean update(long spaceId, long id, String name, String color) {
        return jdbc.update("UPDATE kb_label SET name=?,color=COALESCE(?,color) WHERE id=? AND space_id=?",
                name, color, id, spaceId) > 0;
    }

    public boolean exists(long spaceId, long id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM kb_label WHERE id=? AND space_id=?)",
                Boolean.class, id, spaceId));
    }

    public void delete(long spaceId, long id) {
        jdbc.update("DELETE FROM kb_label WHERE id=? AND space_id=?", id, spaceId);
    }

    public void queueDocuments(long id) {
        jdbc.update("""
                INSERT INTO kb_search_event(node_id,operation)
                SELECT l.node_id,'UPSERT' FROM kb_document_label l JOIN kb_node n ON n.id=l.node_id
                WHERE l.label_id=? AND NOT n.draft AND n.recycled_at IS NULL
                """, id);
    }
}
