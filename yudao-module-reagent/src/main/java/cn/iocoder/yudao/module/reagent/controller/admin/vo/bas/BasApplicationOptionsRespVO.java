package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import java.util.List;

public record BasApplicationOptionsRespVO(List<BasStudyTypeRespVO> studyTypes, List<String> platforms,
                                          boolean designationRequiresSponsor) {
}
