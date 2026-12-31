package cn.iocoder.yudao.module.reagent.service.bas;

import java.util.*;

/** 模板只导出英文标记，中文名称用作界面说明及旧模板兼容。 */
enum BasDesignationField {
    BAS_NO("basNo", "项目号"),
    SPONSOR("sponsor", "申办方"),
    SPONSOR_STUDY_NO("sponsorStudyNo", "申办方项目号"),
    STUDY_DIRECTOR("studyDirector", "专题负责人"),
    REVIEWER_NAME("reviewerName", "批注人"),
    DOCUMENT_NO("documentNo", "单据ID"),
    APPLICANT_NAME("applicantName", "申请人"),
    CREATED_AT("createdAt", "申请时间"),
    STUDY_TITLE("studyTitle", "项目名称"),
    STUDY_TYPE_NAME("studyTypeName", "项目类型"),
    STUDY_TYPE("studyType", "项目类型代码"),
    PLATFORM("platform", "所属平台"),
    CONTRACT_NO("contractNo", "合同编号"),
    METHOD_NO("methodNo", "方法编号"),
    AUTHORITY("authority", "监管机构"),
    ANALYTE("analyte", "分析物"),
    COMPLIANT("compliant", "是否依从法规"),
    STUDY_NUMBER("studyNumber", "研究编号"),
    MATRIX_TYPE("matrixType", "基质类型"),
    BLIND("blind", "是否涉盲"),
    GENETIC_RESOURCES("geneticResources", "是否涉遗"),
    NOTES("notes", "备注"),
    DESIGNATION_VERSION("designationVersion", "任命书版本");

    final String key;
    final String label;
    static final Map<String, String> LABELS;
    private static final Map<String, BasDesignationField> LOOKUP;

    static {
        var labels = new LinkedHashMap<String, String>();
        var lookup = new HashMap<String, BasDesignationField>();
        for (var field : values()) {
            labels.put(field.key, field.label);
            lookup.put(field.key, field);
            lookup.put(field.label, field);
        }
        lookup.put("申办者", SPONSOR);
        lookup.put("申办者项目号", SPONSOR_STUDY_NO);
        lookup.put("委托方项目号", SPONSOR_STUDY_NO);
        LABELS = Collections.unmodifiableMap(labels);
        LOOKUP = Map.copyOf(lookup);
    }

    BasDesignationField(String key, String label) {
        this.key = key;
        this.label = label;
    }

    static BasDesignationField resolve(String name) {
        var field = LOOKUP.get(name);
        if (field == null) {
            throw new IllegalArgumentException("不支持的模板字段：" + name);
        }
        return field;
    }
}
