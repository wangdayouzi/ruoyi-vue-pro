package cn.iocoder.yudao.module.kb.dal.postgresql;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbAttributeMapper {

    record DefinitionRow(long id, String code, String name, String type, String options, boolean required,
                         boolean enabled, int sortOrder) {
    }

    record LabelRow(String name, String color) {
    }

    record DocumentLabel(long nodeId, String name) {
    }

    record DocumentValue(long nodeId, String code, String value) {
    }

    List<DocumentLabel> pageLabels(@Param("ids") List<Long> ids);

    List<DocumentValue> pageValues(@Param("ids") List<Long> ids);

    record ValueRow(String code, String value) {
    }

    Boolean hasValues(@Param("definitionId") long definitionId);

    int upsertDefinition(@Param("spaceId") long spaceId,
                         @Param("code") String code,
                         @Param("name") String name,
                         @Param("type") String type,
                         @Param("options") String options,
                         @Param("required") boolean required,
                         @Param("enabled") boolean enabled,
                         @Param("sortOrder") int sortOrder);

    int queueSpace(@Param("spaceId") long spaceId);

    List<LabelRow> labels(@Param("nodeId") long nodeId);

    int deleteValue(@Param("nodeId") long nodeId, @Param("definitionId") long definitionId);

    int upsertValue(@Param("nodeId") long nodeId,
                    @Param("definitionId") long definitionId,
                    @Param("normalized") String normalized);

    int clearLabels(@Param("nodeId") long nodeId);

    int ensureLabel(@Param("spaceId") long spaceId, @Param("label") String label);

    int linkLabel(@Param("nodeId") long nodeId, @Param("spaceId") long spaceId, @Param("label") String label);

    int queueNode(@Param("nodeId") long nodeId);

    int bumpRevision(@Param("nodeId") long nodeId);

    List<ValueRow> values(@Param("nodeId") long nodeId);

    List<String> labelNames(@Param("nodeId") long nodeId);

    List<DefinitionRow> definitions(@Param("spaceId") long spaceId);
}
