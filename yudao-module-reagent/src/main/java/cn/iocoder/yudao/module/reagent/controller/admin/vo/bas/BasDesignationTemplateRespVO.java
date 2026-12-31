package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import java.util.List;
import java.util.Map;

public record BasDesignationTemplateRespVO(String filename, boolean custom, Long updatedAt,
                                            List<String> required, List<String> optional, Map<String, String> labels) {
}
