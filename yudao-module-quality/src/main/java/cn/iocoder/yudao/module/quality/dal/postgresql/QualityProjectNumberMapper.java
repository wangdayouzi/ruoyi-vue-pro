package cn.iocoder.yudao.module.quality.dal.postgresql;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface QualityProjectNumberMapper {

    record Project(long tenantId, String baseId) {}

    boolean isEnabled(@Param("tenantId") long tenantId);

    Integer selectLastNo(Project project);

    String selectLatestReportNo(Project project);

    String selectShiftConflict(@Param("project") Project project, @Param("targets") List<String> targets);

    int insertIfAbsent(Project project);

    Integer lockCounter(Project project);

    int updateLastNo(@Param("project") Project project, @Param("expected") int expected,
                     @Param("lastNo") int lastNo);
}
