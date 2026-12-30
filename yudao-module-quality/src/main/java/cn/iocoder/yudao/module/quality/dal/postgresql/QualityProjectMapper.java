package cn.iocoder.yudao.module.quality.dal.postgresql;

import com.baomidou.mybatisplus.core.metadata.IPage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface QualityProjectMapper {

    List<String> selectPage(IPage<String> page, @Param("tenantId") long tenantId,
                            @Param("pattern") String pattern, @Param("exact") String exact,
                            @Param("spaces") String spaces, @Param("maxLength") int maxLength);
}
