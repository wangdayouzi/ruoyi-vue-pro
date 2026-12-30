package cn.iocoder.yudao.module.quality.domain;

import java.util.Locale;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

/** 项目号是区分大小写的业务文字。只解析末尾编号段，项目号本身可以含有 -QC-P 或斜杠。 */
public record QualityReportNumber(String baseId, int serial) {
    public static final int MAX_SERIAL = 999;
    public static final int MAX_PROJECT_LENGTH = 92;
    // 与浏览器 trim() 一致。下拉建议也用同一组字符做 btrim，防止从 Excel 粘贴的不换行空格另起计数。
    public static final String EDGE_SPACES = " \t\n\r\f\013\u00a0\u1680\u2000\u2001\u2002\u2003\u2004"
            + "\u2005\u2006\u2007\u2008\u2009\u200a\u2028\u2029\u202f\u205f\u3000\ufeff";
    private static final Pattern INVALID = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}\\p{Cs}\uFFFE\uFFFF\uFEFF\u200B]");
    private static final Pattern NUMBER = Pattern.compile("(.+)(?:-QC-P|/QC/P)([0-9]{3})");

    public QualityReportNumber {
        baseId = projectNumber(baseId);
        if (serial < 1 || serial > MAX_SERIAL) throw invalidParamException("报告序号应为 P001 至 P999");
    }

    public static String normalize(String value) {
        if (value == null) return null;
        int start = 0, end = value.length();
        while (start < end && EDGE_SPACES.indexOf(value.charAt(start)) >= 0) start++;
        while (end > start && EDGE_SPACES.indexOf(value.charAt(end - 1)) >= 0) end--;
        return value.substring(start, end);
    }

    public static String projectNumber(String value) {
        String project = normalize(value);
        if (project == null || project.isEmpty() || project.length() > MAX_PROJECT_LENGTH) {
            throw invalidParamException("请输入不超过 92 个字符的项目号");
        }
        if (INVALID.matcher(project).find()) throw invalidParamException("项目号不能包含换行或控制字符");
        return project;
    }

    public static QualityReportNumber parse(String reportNo) {
        var match = NUMBER.matcher(reportNo == null ? "" : reportNo);
        if (!match.matches()) throw invalidParamException("报告编号格式异常，请核对项目报告");
        return new QualityReportNumber(match.group(1), Integer.parseInt(match.group(2)));
    }

    public String suffix() {
        return String.format(Locale.ROOT, "-QC-P%03d", serial);
    }

    @Override
    public String toString() {
        return baseId + suffix();
    }
}
