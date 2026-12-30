package cn.iocoder.yudao.module.reagent.api.item;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.reagent.dal.dataobject.ReagentItemDO;
import cn.iocoder.yudao.module.reagent.dal.mysql.ReagentItemMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ReagentItemApiImpl implements ReagentItemApi {
    private final ReagentItemMapper mapper;

    @Override
    public PageResult<Item> search(String keyword, int pageNo, int pageSize) {
        PageParam page = new PageParam();
        page.setPageNo(Math.max(1, pageNo));
        page.setPageSize(Math.min(100, Math.max(1, pageSize)));
        var result = mapper.selectActiveProjectPage(page, keyword);
        return new PageResult<>(result.getList().stream().map(this::item).toList(), result.getTotal());
    }

    @Override
    public Item get(Long id) {
        return id == null ? null : item(mapper.selectById(id));
    }

    @Override
    public boolean hasOtherActiveProject(Long id, String baseId) {
        return mapper.existsOtherActiveProject(id, baseId);
    }

    private Item item(ReagentItemDO row) {
        return row == null ? null : new Item(row.getId(), row.getBaseId(), row.getCityId(),
                row.getClinicalNumber(), row.getClinicalName(), row.getStatus());
    }
}
