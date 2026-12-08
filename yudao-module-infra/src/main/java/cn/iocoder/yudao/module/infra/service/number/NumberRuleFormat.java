package cn.iocoder.yudao.module.infra.service.number;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

final class NumberRuleFormat {
    private static final Pattern SEGMENTS = Pattern.compile("\\{\\{|}}|\\{(SEQ|YYYYMMDD|YYYYMM|YYYY|YY|MM|DD)}|[{}]");
    private static final int MAX_NUMBER_LENGTH = 84;

    private NumberRuleFormat() {
    }

    static void validate(String template, String cycle, int digits) {
        if (template.length() > 2048 || template.chars().anyMatch(Character::isISOControl)) {
            throw invalidParamException("编号格式过长或包含控制字符");
        }
        Set<String> tokens = new HashSet<>();
        var matcher = SEGMENTS.matcher(template);
        int sequences = 0;
        while (matcher.find()) {
            String token = matcher.group(1);
            if (token != null) tokens.add(token);
            if ("SEQ".equals(token)) sequences++;
        }
        if (sequences != 1) throw invalidParamException("编号格式必须包含且仅包含一个 {SEQ}");
        boolean hasYear = tokens.contains("YYYY") || tokens.contains("YYYYMM") || tokens.contains("YYYYMMDD");
        boolean hasMonth = tokens.contains("MM") || tokens.contains("YYYYMM") || tokens.contains("YYYYMMDD");
        if (("YEAR".equals(cycle) && !hasYear) || ("MONTH".equals(cycle) && (!hasYear || !hasMonth))) {
            throw invalidParamException("按年重置须包含四位年份，按月重置须包含四位年份和月份");
        }
        if (render(template, padded(1, digits), LocalDate.of(2000, 1, 1)).length() > MAX_NUMBER_LENGTH) {
            throw invalidParamException("生成的编号不能超过 84 个字符");
        }
    }

    static String padded(long number, int digits) {
        return String.format(Locale.ROOT, "%0" + digits + "d", number);
    }

    static String render(String template, String sequence, LocalDate date) {
        return SEGMENTS.matcher(template).replaceAll(match -> {
            String token = match.group(1);
            if (token == null) {
                return switch (match.group()) {
                    case "{{" -> "{";
                    case "}}" -> "}";
                    default -> throw invalidParamException("编号格式包含未知占位符或未配对的花括号");
                };
            }
            return switch (token) {
                case "SEQ" -> sequence;
                case "YYYY" -> date.format(DateTimeFormatter.ofPattern("uuuu", Locale.ROOT));
                case "YY" -> date.format(DateTimeFormatter.ofPattern("uu", Locale.ROOT));
                case "MM" -> date.format(DateTimeFormatter.ofPattern("MM", Locale.ROOT));
                case "DD" -> date.format(DateTimeFormatter.ofPattern("dd", Locale.ROOT));
                case "YYYYMM" -> date.format(DateTimeFormatter.ofPattern("uuuuMM", Locale.ROOT));
                case "YYYYMMDD" -> date.format(DateTimeFormatter.BASIC_ISO_DATE);
                default -> throw invalidParamException("编号格式包含未知占位符");
            };
        });
    }
}
