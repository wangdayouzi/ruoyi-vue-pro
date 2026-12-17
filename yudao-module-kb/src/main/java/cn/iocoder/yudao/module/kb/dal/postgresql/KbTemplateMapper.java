package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.space.KbTemplateStore.Template;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbTemplateMapper {

    record TemplateRow(long id, String name, String description, boolean enabled, int sortOrder, String cover,
                       String configuration) {
    }

    List<Template> list(@Param("orgId") long orgId, @Param("onlyEnabled") boolean onlyEnabled);

    TemplateRow get(@Param("orgId") long orgId, @Param("id") long id, @Param("lock") boolean lock);

    Long insert(@Param("orgId") long orgId,
                @Param("input") String input,
                @Param("configuration") String configuration,
                @Param("actorId") long actorId,
                @Param("description") String description,
                @Param("enabled") boolean enabled,
                @Param("sortOrder") int sortOrder,
                @Param("cover") String cover);

    int update(@Param("input") String input,
               @Param("configuration") String configuration,
               @Param("description") String description,
               @Param("enabled") boolean enabled,
               @Param("sortOrder") int sortOrder,
               @Param("cover") String cover,
               @Param("orgId") long orgId,
               @Param("id") long id);

    int rename(@Param("name") String name, @Param("id") long id, @Param("orgId") long orgId);

    int delete(@Param("id") long id, @Param("orgId") long orgId);

    Long insertBasic(@Param("orgId") long orgId,
                     @Param("name") String name,
                     @Param("configuration") String configuration,
                     @Param("actorId") long actorId);

    Boolean wasApplied(@Param("spaceId") long spaceId, @Param("templateId") long templateId);

    int recordApplication(@Param("spaceId") long spaceId, @Param("templateId") long templateId);
}
