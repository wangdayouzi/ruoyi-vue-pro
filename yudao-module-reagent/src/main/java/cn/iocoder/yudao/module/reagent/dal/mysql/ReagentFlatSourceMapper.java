package cn.iocoder.yudao.module.reagent.dal.mysql;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import cn.iocoder.yudao.module.reagent.dal.dataobject.ReagentInboundFlatDTO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface ReagentFlatSourceMapper {

    @DS("stgpm")
    List<ReagentInboundFlatDTO> selectStagedInbound();

    void lockSnapshot();

    int upsertSnapshot(@Param("rows") List<ReagentInboundFlatDTO> rows, @Param("batch") long batch);

    List<ReagentInboundFlatDTO> selectSnapshotBatch(@Param("batch") long batch);

    long countExistingLinesMissingFromBatch(@Param("batch") long batch);
}
