package cn.iocoder.yudao.module.pms.service.pm.project;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import java.util.*;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

/** Per-task selections use the stable flow key so a rename never changes responsibility. */
public final class PmHandlers {
    private PmHandlers() {}

    public static Map<String,Long> parse(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            if (json.length() > 10000) throw new IllegalArgumentException();
            Map<String,Long> values=JsonUtils.parseObject(json,new TypeReference<Map<String,Long>>() {});
            if (values.size()>80 || values.entrySet().stream().anyMatch(e ->
                    !e.getKey().matches("[a-zA-Z0-9_-]{1,50}") || e.getValue()==null || e.getValue()<=0))
                throw new IllegalArgumentException();
            return values;
        } catch (RuntimeException ex) {
            throw invalidParamException("请检查任务的状态处理人设置");
        }
    }

    public static String encode(Map<String,Long> values) {
        return JsonUtils.toJsonString(values);
    }
}
