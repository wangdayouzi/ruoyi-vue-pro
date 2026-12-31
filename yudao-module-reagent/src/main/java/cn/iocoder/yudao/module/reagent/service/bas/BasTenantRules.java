package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasApplicationOptionsRespVO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasStudyTypeRespVO;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.reagent.enums.ErrorCodeConstants.PROJECT_METHOD_INVALID_REQUEST;

/** 项目类型和发号平台按访问租户维护，列表顺序即页面展示顺序。 */
record BasTenantRules(List<BasStudyTypeRespVO> studyTypes, List<Platform> platforms) {
    // series 用于查找年度计数器，可以与编号中展示的字母不同。
    record Platform(String name, String series, String format) {
        String number(int year, int sequence) {
            return String.format(Locale.ROOT, format, year % 100, sequence);
        }
    }

    private static final Map<Long, BasTenantRules> RULES = Map.of(
            123L, new BasTenantRules( // 上海
                    List.of(new BasStudyTypeRespVO("SA", "样品分析", true),
                            new BasStudyTypeRespVO("MV", "方法验证", false)),
                    List.of(new Platform("宁波小分子平台", "BAS", "MS%02dBAS%04d"),
                            new Platform("宁波免疫平台", "BAS", "%02dBAS%04d"),
                            new Platform("生化免疫实验室", "BAS", "%02dBIL%04d"))),
            124L, new BasTenantRules( // 宁波
                    List.of(new BasStudyTypeRespVO("SA", "样品分析", true),
                            new BasStudyTypeRespVO("MV", "方法验证", false)),
                    List.of(new Platform("宁波小分子平台", "BAS", "MS%02dBAS%04d"),
                            new Platform("宁波免疫平台", "BAS", "%02dBAS%04d"),
                            new Platform("生化免疫实验室", "BIL", "%02dBIL%04d"))));

    static BasTenantRules forTenant(long tenant) {
        ProjectMethodUsers.checkTenant(tenant);
        BasTenantRules rules = RULES.get(tenant);
        if (rules == null) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "当前租户尚未配置项目号规则");
        }
        return rules;
    }

    BasApplicationOptionsRespVO options(boolean designationRequiresSponsor) {
        return new BasApplicationOptionsRespVO(studyTypes, platforms.stream().map(Platform::name).toList(),
                designationRequiresSponsor);
    }

    BasStudyTypeRespVO requireStudyType(String code) {
        return studyTypes.stream().filter(type -> type.code().equals(code)).findFirst()
                .orElseThrow(() -> exception(PROJECT_METHOD_INVALID_REQUEST, "请选择当前租户支持的项目类型"));
    }

    Platform requirePlatform(String name) {
        return platforms.stream().filter(platform -> platform.name().equals(name)).findFirst()
                .orElseThrow(() -> exception(PROJECT_METHOD_INVALID_REQUEST, "请选择当前租户支持的所属平台"));
    }
}
