package cn.iocoder.yudao.module.kb.dal.postgresql;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbLabelMapper {
    record Label(long id, String name, String color) {}

    @Select("SELECT id,name,color FROM kb_label WHERE space_id=#{spaceId} ORDER BY name,id")
    List<Label> list(@Param("spaceId") long spaceId);

    @Insert("INSERT INTO kb_label(space_id,name,color) VALUES (#{spaceId},#{name},#{color})")
    void insert(@Param("spaceId") long spaceId, @Param("name") String name, @Param("color") String color);

    @Update("""
            UPDATE kb_label SET name=#{name}, color=COALESCE(#{color},color)
            WHERE id=#{id} AND space_id=#{spaceId}
            """)
    boolean update(@Param("spaceId") long spaceId, @Param("id") long id,
                   @Param("name") String name, @Param("color") String color);

    @Select("SELECT EXISTS(SELECT 1 FROM kb_label WHERE id=#{id} AND space_id=#{spaceId})")
    boolean exists(@Param("spaceId") long spaceId, @Param("id") long id);

    @Delete("DELETE FROM kb_label WHERE id=#{id} AND space_id=#{spaceId}")
    void delete(@Param("spaceId") long spaceId, @Param("id") long id);

    @Insert("""
            INSERT INTO kb_search_event(node_id,operation)
            SELECT l.node_id,'UPSERT' FROM kb_document_label l JOIN kb_node n ON n.id=l.node_id
            WHERE l.label_id=#{id} AND n.space_id=#{spaceId} AND NOT n.draft AND n.recycled_at IS NULL
            """)
    void queueDocuments(@Param("spaceId") long spaceId, @Param("id") long id);
}
