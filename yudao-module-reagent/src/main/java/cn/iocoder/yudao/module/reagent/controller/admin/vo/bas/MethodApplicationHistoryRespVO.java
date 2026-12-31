package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

public record MethodApplicationHistoryRespVO(String operator, long changedAt, Details before, Details after) {
    public record Details(String sponsor, String analyte, String methodTitle, Long directorId, String directorName, String remark) {
    }
}
