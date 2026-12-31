package cn.iocoder.yudao.module.reagent.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasDesignationTemplateDO;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BasDesignationTemplateMapper extends BaseMapperX<BasDesignationTemplateDO> {
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM form_bas_designation_template WHERE tenant_id=#{tenantId}")
    BasDesignationTemplateDO selectTemplate(@Param("tenantId") long tenantId);

    @InterceptorIgnore(tenantLine = "true")
    @Insert("""
            INSERT INTO form_bas_designation_template (tenant_id, filename, content, updated_by)
            VALUES (#{tenantId}, #{filename}, #{content}, #{updatedBy})
            ON CONFLICT (tenant_id) DO UPDATE SET filename=excluded.filename, content=excluded.content,
                updated_by=excluded.updated_by, updated_at=CURRENT_TIMESTAMP
            """)
    int saveTemplate(BasDesignationTemplateDO row);

    @InterceptorIgnore(tenantLine = "true")
    @Delete("DELETE FROM form_bas_designation_template WHERE tenant_id=#{tenantId}")
    int resetTemplate(@Param("tenantId") long tenantId);
}
