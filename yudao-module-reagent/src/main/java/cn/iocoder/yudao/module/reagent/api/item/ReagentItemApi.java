package cn.iocoder.yudao.module.reagent.api.item;

import cn.iocoder.yudao.framework.common.pojo.PageResult;

public interface ReagentItemApi {
    record Item(Long id, String baseId, Integer cityId, String clinicalNumber, String clinicalName, Integer status) {}
    PageResult<Item> search(String keyword, int pageNo, int pageSize);
    Item get(Long id);
    boolean hasOtherActiveProject(Long id, String baseId);
}
