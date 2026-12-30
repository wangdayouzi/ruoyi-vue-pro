package cn.iocoder.yudao.module.reagent.api.item;

import cn.iocoder.yudao.framework.common.pojo.PageResult;

public interface ReagentItemApi {
    record Item(Long id, String baseId, Integer cityId, String clinicalNumber, String clinicalName, Integer status) {
        public Item {
            // 同步表可能带首尾空格，供业务使用的项目号统一清理，不回写来源表。
            baseId = baseId == null ? null : baseId.strip();
        }
    }
    PageResult<Item> search(String keyword, int pageNo, int pageSize);
    Item get(Long id);
    boolean hasOtherActiveProject(Long id, String baseId);
}
