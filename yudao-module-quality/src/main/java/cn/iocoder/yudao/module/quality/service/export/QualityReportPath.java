package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.module.quality.domain.QualityReportNumber;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;

/** 浏览器归档和服务器缓存共用报告文件名，服务器另隔离可能折叠大小写的目录。 */
public record QualityReportPath(List<String> directory, String filename) {
    private static final Pattern UNSAFE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}<>:\"/\\\\|?*]");
    private static final Pattern RESERVED = Pattern.compile(
            "(?i)(CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|(?:COM|LPT)[1-9¹²³])(?: *\\..*)?");
    private static final Pattern GENERATED_SUFFIX = Pattern.compile("(?i)-[0-9a-f]{12}$");

    public static QualityReportPath of(String number, int versionNo, String sentDate, String platform) {
        check(versionNo > 0, "报告版本无效，无法生成文件");
        var parsed = QualityReportNumber.parse(number);
        String project = segment(parsed.baseId());
        String name = project + parsed.suffix() + "-V" + versionNo;
        String year = LocalDate.parse(sentDate).getYear() + "年";
        return new QualityReportPath(List.of(year, segment(platform), project), name);
    }

    String cacheDirectory() {
        // NB001 和 nb001 可以各有 P001。服务器没有人工覆盖确认，不能共享同一个目录。
        String folder = String.join("/", directory);
        String project = directory.get(2);
        if (project.equals(project.toUpperCase(Locale.ROOT)) || GENERATED_SUFFIX.matcher(project).find()) return folder;
        return withSuffix(folder, project);
    }

    private static String segment(String original) {
        if (original == null || original.isBlank()) return "未分类";
        String normalized = Normalizer.normalize(original, Normalizer.Form.NFC);
        String name = UNSAFE.matcher(normalized).replaceAll("_").strip().replaceFirst("[. ]+$", "");
        if (name.isEmpty() || RESERVED.matcher(name).matches()) name = "_" + name;
        if (name.getBytes(StandardCharsets.UTF_8).length > 175)
            name = name.substring(0, name.offsetByCodePoints(0, Math.min(40, name.codePointCount(0, name.length()))));
        // 项目号允许手输，字面值恰好是另一项目清洗后的名称时，也要区分两者。
        if (name.equals(original) && !GENERATED_SUFFIX.matcher(name).find()) return name;
        return withSuffix(name, original);
    }

    private static String withSuffix(String name, String original) {
        return name + "-" + sha256(original.getBytes(StandardCharsets.UTF_8)).substring(0, 12);
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
