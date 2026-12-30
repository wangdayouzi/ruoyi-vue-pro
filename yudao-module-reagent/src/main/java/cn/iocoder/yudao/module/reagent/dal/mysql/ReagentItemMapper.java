package cn.iocoder.yudao.module.reagent.dal.mysql;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.mybatis.core.util.SqlDialectUtils;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.ReagentItemPageReqVO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.ReagentItemDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 项目号（本地同步表）Mapper
 *
 * @author yudao
 */
@Mapper
public interface ReagentItemMapper extends BaseMapperX<ReagentItemDO> {

    default PageResult<ReagentItemDO> selectPage(ReagentItemPageReqVO reqVO) {
        return selectPage(reqVO, new LambdaQueryWrapperX<ReagentItemDO>()
                .apply(StringUtils.hasText(reqVO.getBaseId()), "base_id ILIKE {0}", "%" + reqVO.getBaseId() + "%")
                .eqIfPresent(ReagentItemDO::getClinicalId, reqVO.getClinicalId())
                .apply(StringUtils.hasText(reqVO.getClinicalNumber()), "clinical_number ILIKE {0}", "%" + reqVO.getClinicalNumber() + "%")
                .apply(StringUtils.hasText(reqVO.getClinicalName()), "clinical_name ILIKE {0}", "%" + reqVO.getClinicalName() + "%")
                .eqIfPresent(ReagentItemDO::getCityId, reqVO.getCityId())
                .eqIfPresent(ReagentItemDO::getReviewStatus, reqVO.getReviewStatus())
                .eqIfPresent(ReagentItemDO::getStatus, reqVO.getStatus())
                .orderByDesc(ReagentItemDO::getSyncTime)
                .orderByAsc(ReagentItemDO::getBaseId)
                .orderByAsc(ReagentItemDO::getId));
    }

    /** 下拉选项：项目号/方案名称/方案编号模糊搜索，可按临床方案ID过滤，最多 50 条 */
    default List<ReagentItemDO> selectOptions(Long clinicalId, String keyword) {
        return selectList(new LambdaQueryWrapperX<ReagentItemDO>()
                .eq(ReagentItemDO::getStatus, 0)
                .eqIfPresent(ReagentItemDO::getClinicalId, clinicalId)
                .and(StrUtil.isNotBlank(keyword), w -> w
                        .apply("base_id ILIKE {0}", "%" + keyword + "%")
                        .or().apply("clinical_name ILIKE {0}", "%" + keyword + "%")
                        .or().apply("clinical_number ILIKE {0}", "%" + keyword + "%"))
                .orderByAsc(ReagentItemDO::getBaseId)
                .last("LIMIT 50"));
    }

    /** 可选项目分页。按字面值匹配项目号、方案编号和方案名称，相同项目号按 ID 稳定排序。 */
    default PageResult<ReagentItemDO> selectActiveProjectPage(PageParam page, String keyword) {
        var query = new LambdaQueryWrapperX<ReagentItemDO>();
        query.select(ReagentItemDO::getId, ReagentItemDO::getBaseId, ReagentItemDO::getCityId,
                ReagentItemDO::getClinicalNumber, ReagentItemDO::getClinicalName, ReagentItemDO::getStatus);
        query.eq(ReagentItemDO::getStatus, 0)
                .isNotNull(ReagentItemDO::getBaseId)
                .apply("btrim(base_id, {0}) <> ''", " \t\r\n　");
        if (StringUtils.hasText(keyword)) {
            String pattern = "%" + SqlDialectUtils.escapeLike(keyword.trim()) + "%";
            query.and(w -> w.apply("base_id ILIKE {0} ESCAPE '!'", pattern)
                    .or().apply("clinical_number ILIKE {0} ESCAPE '!'", pattern)
                    .or().apply("clinical_name ILIKE {0} ESCAPE '!'", pattern));
        }
        query.orderByDesc(ReagentItemDO::getBaseId).orderByAsc(ReagentItemDO::getId);
        return selectPage(page, query);
    }

    default boolean existsOtherActiveProject(Long id, String baseId) {
        return exists(new LambdaQueryWrapperX<ReagentItemDO>()
                .eq(ReagentItemDO::getStatus, 0)
                .apply("btrim(base_id, {0}) = {1}", " \t\r\n　", baseId.strip())
                .ne(ReagentItemDO::getId, id));
    }

    /** 批量 upsert（按 id 幂等；同步更新方案名称/编号） */
    int batchUpsertItem(@Param("list") List<ReagentItemDO> list);

    /** 全量同步后：停用本次批次未出现的正常行（源表已删除 → status=1） */
    int disableMissingBatch(@Param("batch") Long batch);

}
