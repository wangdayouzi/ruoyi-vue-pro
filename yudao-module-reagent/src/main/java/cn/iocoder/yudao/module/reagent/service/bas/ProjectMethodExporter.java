package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.framework.excel.core.util.ExcelUtils;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasApplicationRespVO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.MethodApplicationRespVO;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.function.Function;
import java.util.List;

@Component
public class ProjectMethodExporter {
    public enum SortOrder {
        TIME_DESC, TIME_ASC, NUMBER_ASC, NUMBER_DESC;

        private <T> Comparator<T> comparator(Function<T, Long> time, Function<T, String> number) {
            Comparator<T> byNumber = Comparator.comparing(number);
            return switch (this) {
                case TIME_DESC -> Comparator.comparing(time, Comparator.nullsLast(Comparator.reverseOrder()));
                case TIME_ASC -> Comparator.comparing(time, Comparator.nullsLast(Comparator.naturalOrder()));
                case NUMBER_ASC -> byNumber;
                case NUMBER_DESC -> byNumber.reversed();
            };
        }
    }

    public void projects(HttpServletResponse response, List<BasApplicationRespVO> records, SortOrder order) throws IOException {
        List<List<String>> headers = List.of("合同编号", "所属平台",
                "Name of the regulatory authority监管机构名称\n1.FDA    2.NMPA     3.NA",
                "方法编号", "Study BAS No.\u00a0\u00a0\u00a0\u00a0 项目号",
                "Sponsor Study\u00a0 No.申办方项目号(Only for SA仅适用于样品分析)",
                "项目类型", "Sponsor\n申办方", "Analyte\n分析物",
                "Study title（项目名称）", "SD 专题负责人", "是否依从法规\u00a0\u00a0*",
                "Study Number 研究编号", "基质类型\n（血清、血浆、全血）\u00a0", "是否涉盲", "是否涉遗", "备注")
                .stream().map(List::of).toList();
        List<List<Object>> rows = records.stream()
                .sorted(order.comparator(BasApplicationRespVO::createdAt, BasApplicationRespVO::basNo)).map(row -> {
            var details = row.details();
            return Arrays.<Object>asList(details.contractNo(), details.platform(), details.authority(), details.methodNo(),
                    row.basNo(),
                    details.sponsorStudyNo(), details.studyType(), details.sponsor(), details.analyte(),
                    details.studyTitle(), details.studyDirector(), yesNo(details.compliant()), details.studyNumber(),
                    details.matrixType(), yesNo(details.blind()), yesNo(details.geneticResources()),
                    details.notes());
        }).toList();
        ExcelUtils.write(response, "项目BAS号申请.xlsx", "项目BAS号", headers, rows);
    }

    public void methods(HttpServletResponse response, List<MethodApplicationRespVO> records, SortOrder order) throws IOException {
        List<List<String>> headers = List.of("Method No.方法号", "Draft method No. of first version 第一版本方法草案号",
                "Sponsor（申办方）", "Analyte（分析物）", "Method title（方法名称）", "SD/专题负责人", "备注")
                .stream().map(List::of).toList();
        List<List<Object>> rows = records.stream()
                .sorted(order.comparator(MethodApplicationRespVO::createdAt, MethodApplicationRespVO::methodNo)).map(row -> Arrays.<Object>asList(row.methodNo(),
                row.draftNo(), row.sponsor(), row.analyte(), row.methodTitle(), row.directorName(), row.remark())).toList();
        ExcelUtils.write(response, "方法号申请.xlsx", "方法号", headers, rows);
    }

    private static String yesNo(Boolean value) {
        return value == null ? "" : value ? "是" : "否";
    }
}
