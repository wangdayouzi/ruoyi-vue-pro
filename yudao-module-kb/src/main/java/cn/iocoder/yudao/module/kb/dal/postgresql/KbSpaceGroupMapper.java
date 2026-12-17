package cn.iocoder.yudao.module.kb.dal.postgresql;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Set;

// 知识库按组织和空间授权，这些表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbSpaceGroupMapper {
    record GroupRow(long id, String name, Long spaceId) {}

    @Select("""
            SELECT g.id, g.name, i.space_id
            FROM kb_space_group g LEFT JOIN kb_space_group_item i ON i.group_id = g.id
            WHERE g.user_id = #{userId}
            ORDER BY g.name, g.id, i.space_id
            """)
    List<GroupRow> list(@Param("userId") long userId);

    @Select(value = "INSERT INTO kb_space_group(user_id,name) VALUES (#{userId},#{name}) RETURNING id",
            affectData = true)
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    long create(@Param("userId") long userId, @Param("name") String name);

    @Update("UPDATE kb_space_group SET name=#{name} WHERE id=#{id} AND user_id=#{userId}")
    int rename(@Param("userId") long userId, @Param("id") long id, @Param("name") String name);

    @Delete("DELETE FROM kb_space_group WHERE id=#{id} AND user_id=#{userId}")
    int delete(@Param("userId") long userId, @Param("id") long id);

    @Delete("DELETE FROM kb_space_group_item WHERE group_id=#{id}")
    void clearItems(@Param("id") long id);

    @Insert("""
            <script>
            INSERT INTO kb_space_group_item(group_id,space_id) VALUES
            <foreach collection="spaceIds" item="spaceId" separator=",">
                (#{id}, #{spaceId})
            </foreach>
            </script>
            """)
    void addItems(@Param("id") long id, @Param("spaceIds") Set<Long> spaceIds);
}
