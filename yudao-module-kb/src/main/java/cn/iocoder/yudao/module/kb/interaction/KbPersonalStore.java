package cn.iocoder.yudao.module.kb.interaction;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class KbPersonalStore {
    private final JdbcTemplate jdbc;

    public enum Target {
        SPACE("kb_space_personal_item", "space_id"),
        NODE("kb_personal_item", "node_id");

        final String table;
        final String idColumn;

        Target(String table, String idColumn) {
            this.table = table;
            this.idColumn = idColumn;
        }
    }

    public record Entry(Target target, long id, long spaceId, OffsetDateTime time) {
    }

    public boolean exists(long userId, Target target, long id, KbInteractionService.Kind kind) {
        String sql = "SELECT EXISTS(SELECT 1 FROM %s WHERE user_id=? AND kind=? AND %s=?)"
                .formatted(target.table, target.idColumn);
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, Boolean.class, userId, kind.name(), id));
    }

    public void mark(long userId, Target target, long id, KbInteractionService.Kind kind, boolean selected) {
        if (selected) {
            String sql = """
                    INSERT INTO %s(user_id,kind,%s) VALUES (?,?,?)
                    ON CONFLICT (user_id,kind,%s) DO UPDATE SET updated_at=CURRENT_TIMESTAMP
                    """.formatted(target.table, target.idColumn, target.idColumn);
            jdbc.update(sql, userId, kind.name(), id);
        } else {
            String sql = "DELETE FROM %s WHERE user_id=? AND kind=? AND %s=?"
                    .formatted(target.table, target.idColumn);
            jdbc.update(sql, userId, kind.name(), id);
        }
    }

    public List<Entry> list(long userId, KbInteractionService.Kind kind) {
        return jdbc.query("""
                SELECT target,id,space_id,updated_at FROM (
                    SELECT 'SPACE' AS target,space_id AS id,space_id,updated_at
                    FROM kb_space_personal_item WHERE user_id=? AND kind=?
                    UNION ALL
                    SELECT 'NODE',item.node_id,node.space_id,item.updated_at
                    FROM kb_personal_item item JOIN kb_node node ON node.id=item.node_id
                    WHERE item.user_id=? AND item.kind=?
                ) items ORDER BY updated_at DESC,target,id DESC
                """, (row, index) -> new Entry(Target.valueOf(row.getString(1)), row.getLong(2),
                row.getLong(3), row.getObject(4, OffsetDateTime.class)), userId, kind.name(), userId, kind.name());
    }
}

