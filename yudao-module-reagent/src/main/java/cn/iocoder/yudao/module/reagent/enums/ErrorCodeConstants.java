package cn.iocoder.yudao.module.reagent.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * Reagent 错误码枚举
 *
 * @author yudao
 */
public interface ErrorCodeConstants {

    // ========== 项目方法管理（1-050-007-000） ==========
    ErrorCode PROJECT_METHOD_INVALID_REQUEST = new ErrorCode(1_050_007_000, "{}");
    ErrorCode PROJECT_METHOD_NOT_EXISTS = new ErrorCode(1_050_007_001, "{}");
    ErrorCode PROJECT_METHOD_FORBIDDEN = new ErrorCode(1_050_007_002, "{}");
    ErrorCode PROJECT_METHOD_CONFLICT = new ErrorCode(1_050_007_003, "{}");

    // ========== 试剂基础数据 (1-050-000-000) ==========
    ErrorCode REAGENT_BASE_NOT_EXISTS      = new ErrorCode(1_050_000_000, "试剂不存在");
    ErrorCode REAGENT_BASE_BAS_ID_DUPLICATE = new ErrorCode(1_050_000_001, "试剂编号已存在");

    // ========== 试剂批号 (1-050-001-000) ==========
    ErrorCode REAGENT_LOT_NOT_EXISTS       = new ErrorCode(1_050_001_000, "试剂批号不存在");
    ErrorCode REAGENT_LOT_NO_DUPLICATE     = new ErrorCode(1_050_001_001, "该试剂下批号已存在");

    // ========== 申请单 (1-050-002-000) ==========
    ErrorCode REAGENT_APPLY_NOT_EXISTS     = new ErrorCode(1_050_002_000, "申请单不存在");
    ErrorCode REAGENT_APPLY_CANNOT_EDIT    = new ErrorCode(1_050_002_001, "当前状态不允许修改");
    ErrorCode REAGENT_APPLY_NO_ITEMS       = new ErrorCode(1_050_002_002, "申请单明细不能为空");
    ErrorCode REAGENT_APPLY_QTY_EXCEEDED   = new ErrorCode(1_050_002_003, "发货数量超过需求数量");

    // ========== 发货单 (1-050-003-000) ==========
    ErrorCode REAGENT_SHIPMENT_NOT_EXISTS  = new ErrorCode(1_050_003_000, "发货单不存在");
    ErrorCode REAGENT_SHIPMENT_QTY_REQUIRED = new ErrorCode(1_050_003_002, "本次发货数量必须大于0");

    // ========== 试剂标签打印 (1-050-004-000) ==========
    ErrorCode REAGENT_LABEL_PRINTER_NOT_AVAILABLE = new ErrorCode(1_050_004_000, "标签打印机不存在或未启用");
    ErrorCode REAGENT_LABEL_JOB_NOT_EXISTS = new ErrorCode(1_050_004_001, "标签打印任务不存在");
    ErrorCode REAGENT_LABEL_AGENT_UNAUTHORIZED = new ErrorCode(1_050_004_002, "标签打印代理身份校验失败");
    ErrorCode REAGENT_LABEL_JOB_STATUS_INVALID = new ErrorCode(1_050_004_003, "标签打印任务状态不合法");
    ErrorCode REAGENT_LABEL_TEMPLATE_NOT_AVAILABLE = new ErrorCode(1_050_004_004, "标签模板不存在或未启用");

    // ========== 领用台账（1-050-005-000） ==========
    ErrorCode SAMPLE_LOAN_NOT_EXISTS = new ErrorCode(1_050_005_000, "领用记录不存在");
    ErrorCode SAMPLE_LOAN_NOT_BORROWING = new ErrorCode(1_050_005_002, "该领用记录已结束，不能重复操作");
    ErrorCode SAMPLE_LOAN_LOCATION_INVALID = new ErrorCode(1_050_005_003, "站点或楼层未启用，请重新选择");

    // ========== 临床方案 / 项目号同步（1-050-006-000） ==========
    ErrorCode REAGENT_CLINICAL_NOT_EXISTS = new ErrorCode(1_050_006_000, "临床方案不存在");
    ErrorCode REAGENT_BASIC_DATA_SOURCE_EMPTY = new ErrorCode(1_050_006_001, "源库 think_clinical / think_items 均为空，已中止同步，避免误停用本地数据");

}
