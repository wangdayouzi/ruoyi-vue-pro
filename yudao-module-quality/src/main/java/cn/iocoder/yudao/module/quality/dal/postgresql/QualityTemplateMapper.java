package cn.iocoder.yudao.module.quality.dal.postgresql;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

@Mapper
public interface QualityTemplateMapper {
    record Info(String version, String filename, boolean builtin, LocalDateTime updatedAt) {}
    record Document(byte[] content) {}

    Info selectCurrent(@Param("tenantId") long tenantId);

    Document selectContent(@Param("tenantId") long tenantId, @Param("id") long id);

    Long lockTenant(@Param("tenantId") long tenantId);

    int insert(@Param("tenantId") long tenantId, @Param("filename") String filename,
               @Param("content") byte[] content, @Param("actor") long actor);
}
