package cn.iocoder.yudao.module.reagent.api.item;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.reagent.dal.dataobject.ReagentItemDO;
import cn.iocoder.yudao.module.reagent.dal.mysql.ReagentItemMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class ReagentItemApiImpl implements ReagentItemApi {
    private final ReagentItemMapper mapper;

    public PageResult<Item> search(String keyword, int pageNo, int pageSize) {
        PageParam p = new PageParam();
        p.setPageNo(Math.max(1, pageNo));
        p.setPageSize(Math.min(100, Math.max(1, pageSize)));
        var query = new LambdaQueryWrapperX<ReagentItemDO>();
        query.eq(ReagentItemDO::getStatus, 0).isNotNull(ReagentItemDO::getBaseId)
                .ne(ReagentItemDO::getBaseId, "").orderByDesc(ReagentItemDO::getBaseId).orderByAsc(ReagentItemDO::getId);
        if (StringUtils.hasText(keyword)) {
            query.apply("(base_id ILIKE {0} OR clinical_number ILIKE {0} OR clinical_name ILIKE {0})",
                    "%" + keyword.trim() + "%");
        }
        var result = mapper.selectPage(p, query);
        return new PageResult<>(result.getList().stream().map(this::item).toList(), result.getTotal());
    }

    public Item get(Long id) {
        return id == null ? null : item(mapper.selectById(id));
    }

    @Override
    public boolean hasOtherActiveProject(Long id, String baseId) {
        return mapper.selectCount(new LambdaQueryWrapperX<ReagentItemDO>()
                .eq(ReagentItemDO::getStatus, 0)
                .eq(ReagentItemDO::getBaseId, baseId)
                .ne(ReagentItemDO::getId, id)) > 0;
    }

    private Item item(ReagentItemDO row) {
        return row == null ? null : new Item(row.getId(), row.getBaseId(), row.getCityId(),
                row.getClinicalNumber(), row.getClinicalName(), row.getStatus());
    }
}
