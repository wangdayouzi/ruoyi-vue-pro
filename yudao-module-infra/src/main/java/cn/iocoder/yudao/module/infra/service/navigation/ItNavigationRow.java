package cn.iocoder.yudao.module.infra.service.navigation;

import lombok.Data;
import org.apache.fesod.sheet.annotation.ExcelProperty;

@Data
public class ItNavigationRow {

    @ExcelProperty("分类路径")
    private String category;

    @ExcelProperty("系统名称")
    private String system;

    @ExcelProperty("系统简称")
    private String alias;

    @ExcelProperty("系统备注")
    private String systemRemark;

    @ExcelProperty("图标")
    private String icon;

    @ExcelProperty("Logo 地址")
    private String iconUrl;

    @ExcelProperty("使用 Logo")
    private String useLogo;

    @ExcelProperty("图标颜色")
    private String color;

    @ExcelProperty("系统排序")
    private Integer systemSort;

    @ExcelProperty("系统启用")
    private String systemEnabled;

    @ExcelProperty("入口名称")
    private String entry;

    @ExcelProperty("入口地址")
    private String url;

    @ExcelProperty("环境")
    private String environment;

    @ExcelProperty("入口备注")
    private String entryRemark;

    @ExcelProperty("入口排序")
    private Integer entrySort;

    @ExcelProperty("入口启用")
    private String entryEnabled;

    @ExcelProperty("默认入口")
    private String defaultEntry;

    @ExcelProperty("首页展示")
    private String showOnHome;

    @ExcelProperty("首页排序")
    private Integer homeSort;
}
