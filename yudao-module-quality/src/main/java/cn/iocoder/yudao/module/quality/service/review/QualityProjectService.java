package cn.iocoder.yudao.module.quality.service.review;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.util.SqlDialectUtils;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityProjectMapper;
import cn.iocoder.yudao.module.quality.domain.QualityReportNumber;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 基础项目只提供输入建议。项目变更不影响 QC 已保存的文字和计数。 */
@Service
@RequiredArgsConstructor
public class QualityProjectService {
    private final QualityAccess access;
    private final QualityProjectMapper mapper;

    public PageResult<String> search(String keyword, int pageNo, int pageSize) {
        var page = new Page<String>(Math.max(1, pageNo), Math.min(100, Math.max(1, pageSize)));
        // 精确匹配的排序包含绑定参数，分页总数须按完整子查询统计，不能把 ORDER BY 留在 COUNT(*) 上。
        page.setOptimizeCountSql(false);
        String exact = QualityReportNumber.normalize(keyword);
        String pattern = exact == null || exact.isEmpty() ? null : "%" + SqlDialectUtils.escapeLike(exact) + "%";
        var rows = mapper.selectPage(page, access.tenant(), pattern, exact, QualityReportNumber.EDGE_SPACES,
                QualityReportNumber.MAX_PROJECT_LENGTH);
        return new PageResult<>(rows, page.getTotal());
    }
}
