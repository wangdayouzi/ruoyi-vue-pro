package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasApplicationDetailsVO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasDesignationTemplateRespVO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasApplicationDO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasDesignationTemplateDO;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasDesignationTemplateMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.reagent.enums.ErrorCodeConstants.PROJECT_METHOD_INVALID_REQUEST;
import static cn.iocoder.yudao.module.reagent.service.bas.ProjectMethodUsers.checkTenant;

@Service
@RequiredArgsConstructor
public class BasDesignationTemplateService {
    public static final int MAX_BYTES = BasDesignationTemplate.MAX_BYTES;
    private static final long NINGBO = 124L;
    private static final List<String> COMMON = List.of("basNo", "sponsorStudyNo", "studyDirector", "reviewerName");
    private static final List<String> V3 = List.of("basNo", "sponsor", "sponsorStudyNo", "studyDirector", "reviewerName");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.of("Asia/Shanghai"));

    private final BasDesignationTemplateMapper mapper;
    private final ProjectMethodUsers users;

    public BasDesignationTemplateRespVO info(long tenant) {
        checkTenant(tenant);
        var row = mapper.selectTemplate(tenant);
        var required = required(tenant);
        return new BasDesignationTemplateRespVO(row == null ? defaultName(tenant) : row.getFilename(),
                row != null, row == null ? null : row.getUpdatedAt().toInstant().toEpochMilli(), required,
                BasDesignationField.LABELS.keySet().stream().filter(key -> !required.contains(key)).toList(),
                BasDesignationField.LABELS);
    }

    public void upload(long tenant, long operator, String filename, byte[] bytes) {
        checkTenant(tenant);
        if (filename == null || filename.length() > 200 || !filename.toLowerCase(Locale.ROOT).endsWith(".docx")
                || filename.chars().anyMatch(Character::isISOControl) || filename.matches(".*[\\\\/:*?\"<>|].*")
                || bytes.length == 0 || bytes.length > BasDesignationTemplate.MAX_BYTES) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "请上传不超过 5 MB 的 DOCX 文件，文件名不超过 200 字");
        }
        var row = new BasDesignationTemplateDO();
        row.setTenantId(tenant);
        row.setUpdatedBy(operator);
        row.setFilename(filename);
        try {
            byte[] prepared = BasDesignationTemplate.prepare(bytes, required(tenant));
            if (prepared.length > BasDesignationTemplate.MAX_BYTES) {
                throw new IllegalArgumentException("处理后的模板超过 5 MB，请压缩图片");
            }
            row.setContent(prepared);
        } catch (IOException e) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "无法读取模板，请检查 DOCX 格式、文件大小及是否加密");
        } catch (IllegalArgumentException e) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, e.getMessage());
        }
        mapper.saveTemplate(row);
    }

    public void reset(long tenant) {
        checkTenant(tenant);
        mapper.resetTemplate(tenant);
    }

    public BasDesignationTemplateDO current(long tenant) throws IOException {
        checkTenant(tenant);
        var row = mapper.selectTemplate(tenant);
        if (row != null) {
            return row;
        }
        var builtin = new BasDesignationTemplateDO();
        builtin.setTenantId(tenant);
        builtin.setFilename(defaultName(tenant));
        builtin.setContent(defaultContent(tenant));
        return builtin;
    }

    static byte[] defaultContent(long tenant) throws IOException {
        checkTenant(tenant);
        var resource = new ClassPathResource(tenant == NINGBO
                ? "templates/bas-designation-nb.docx" : "templates/bas-designation.docx");
        return BasDesignationTemplate.prepare(resource.getContentAsByteArray(), required(tenant));
    }

    private static String defaultName(long tenant) {
        return tenant == NINGBO ? "宁波-专题负责人的任命-V3.docx" : "上海-专题负责人的任命-V2.docx";
    }

    static boolean requiresSponsor(long tenant) {
        return tenant == NINGBO;
    }

    private static List<String> required(long tenant) {
        return tenant == NINGBO ? V3 : COMMON;
    }

    byte[] render(long tenant, BasApplicationDO row, BasApplicationDetailsVO d, String sponsorNo, String reviewer)
            throws IOException {
        var cache = new EnumMap<BasDesignationField, String>(BasDesignationField.class);
        return BasDesignationTemplate.render(current(tenant).getContent(), field -> cache.computeIfAbsent(field, key -> {
            Object value = switch (key) {
                case BAS_NO -> row.getBasNo();
                case SPONSOR -> {
                    if (requiresSponsor(tenant) && (d.sponsor() == null || d.sponsor().isBlank())) {
                        throw exception(PROJECT_METHOD_INVALID_REQUEST, "请先补全申办方，再下载任命书");
                    }
                    yield Objects.toString(d.sponsor(), "").strip();
                }
                case SPONSOR_STUDY_NO -> sponsorNo;
                case STUDY_DIRECTOR -> d.studyDirector().strip();
                case REVIEWER_NAME -> reviewer;
                case DOCUMENT_NO -> row.getDocumentNo();
                case APPLICANT_NAME -> row.getApplicantId() == null ? null : ProjectMethodUsers.name(
                        users.names(tenant, List.of(row.getApplicantId())), row.getApplicantId());
                case CREATED_AT -> row.getCreatedAt() == null ? null : DATE.format(row.getCreatedAt());
                case STUDY_TITLE -> d.studyTitle();
                case STUDY_TYPE_NAME -> BasTenantRules.forTenant(tenant).requireStudyType(d.studyType()).name();
                case STUDY_TYPE -> d.studyType();
                case PLATFORM -> d.platform();
                case CONTRACT_NO -> d.contractNo();
                case METHOD_NO -> d.methodNo();
                case AUTHORITY -> d.authority() == null ? null : d.authority().replace(',', '、');
                case ANALYTE -> d.analyte();
                case COMPLIANT -> d.compliant();
                case STUDY_NUMBER -> d.studyNumber();
                case MATRIX_TYPE -> d.matrixType();
                case BLIND -> d.blind();
                case GENETIC_RESOURCES -> d.geneticResources();
                case NOTES -> d.notes();
                case DESIGNATION_VERSION -> row.getDesignationVersion();
            };
            return value instanceof Boolean flag ? (flag ? "是" : "否") : Objects.toString(value, "");
        }));
    }
}
