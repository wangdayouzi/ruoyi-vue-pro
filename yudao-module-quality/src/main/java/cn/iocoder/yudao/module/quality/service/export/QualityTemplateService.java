package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityTemplateMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityTemplateMapper.Info;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.Locale;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;
import static cn.iocoder.yudao.module.system.service.tenant.CompanyTenantAccountScope.SHANGHAI_TENANT_ID;

@Service
@RequiredArgsConstructor
public class QualityTemplateService {
    static final String BUILTIN = "tpl3";
    static final String BUILTIN_SH = "tpl3-sh";
    private static final String STALE = "报告模板已更新，请重新打开后再操作";
    private final QualityTemplateMapper mapper;
    private final QualityAccess access;
    private final QualityReviewWordRenderer renderer;

    private long managerTenant() {
        access.require("review:query");
        if (!access.all("review")) throw new AccessDeniedException("无报告模板管理权限");
        return access.tenant();
    }

    private Info latest(long tenant) {
        Info info = mapper.selectCurrent(tenant);
        if (info == null) return new Info(builtinVersion(tenant), builtinName(tenant), true, null);
        // 恢复内置的旧记录保留编辑版本和时间，下载名称随当前内置原件更新。
        return info.builtin() ? new Info(info.version(), builtinName(tenant), true, info.updatedAt()) : info;
    }

    private static String builtinVersion(long tenant) {
        return tenant == SHANGHAI_TENANT_ID ? BUILTIN_SH : BUILTIN;
    }

    private static String builtinName(long tenant) {
        return tenant == SHANGHAI_TENANT_ID ? "上海-QC项目审核报告-V2-模板.docx" : "宁波-QC项目审核报告-V6-模板.docx";
    }

    /** 宁波内置报告无发现项时仍需填写截止日期。旧报告继续遵循首次提交时的版式。 */
    public static boolean requiresDeadline(String version) {
        return QualityReviewWordRenderer.isBuiltin(version) && !version.endsWith("-sh");
    }

    public Info get() {
        return latest(managerTenant());
    }

    // 供提交使用，不要求提交人有模板管理权限。恢复内置后仍用独立的编辑版本防止旧页面覆盖。
    public String currentVersion() {
        long tenant = access.tenant();
        Info info = latest(tenant);
        return info.builtin() ? builtinVersion(tenant) : info.version();
    }

    public byte[] download(String version) throws Exception {
        long tenant = managerTenant();
        Info info = latest(tenant);
        check(info.version().equals(version), STALE);
        return info.builtin() ? renderer.defaultTemplate(builtinVersion(tenant)) : load(tenant, version);
    }

    public byte[] example() throws Exception {
        return renderer.defaultTemplate(builtinVersion(managerTenant()));
    }

    // 后台补生成时没有登录上下文，只能按报告快照中的租户和版本精确读取。
    byte[] load(long tenant, String version) {
        check(version != null && version.matches("t[1-9][0-9]{0,18}"), "报告模板版本无效");
        long id;
        try {
            id = Long.parseLong(version.substring(1));
        } catch (NumberFormatException ex) {
            throw invalidParamException("报告模板版本无效");
        }
        var document = mapper.selectContent(tenant, id);
        check(document != null, "找不到该报告使用的模板，请联系管理员");
        return document.content();
    }

    @Transactional(rollbackFor = Exception.class)
    public Info upload(String expectedVersion, MultipartFile file) {
        long tenant = managerTenant();
        check(!file.isEmpty() && file.getSize() <= QualityReviewWordRenderer.MAX_TEMPLATE_BYTES,
                "请选择非空且不超过 5 MB 的 Word 模板");
        String filename = file.getOriginalFilename();
        check(filename != null && filename.length() <= 255 && filename.length() > 5
                && filename.toLowerCase(Locale.ROOT).endsWith(".docx")
                && filename.matches("[^\\\\/:*?\"<>|\\p{Cntrl}]+"), "请使用有效的 .docx 文件名");
        byte[] bytes;
        try {
            bytes = file.getBytes();
            renderer.validateUploadTemplate(bytes);
        } catch (ServiceException ex) {
            throw ex;
        } catch (Exception ex) {
            throw invalidParamException("无法读取模板，请下载占位符示例，修改并另存为 .docx 后重试");
        }
        return activate(tenant, expectedVersion, filename, bytes);
    }

    @Transactional(rollbackFor = Exception.class)
    public Info reset(String expectedVersion) {
        long tenant = managerTenant();
        return activate(tenant, expectedVersion, builtinName(tenant), null);
    }

    private Info activate(long tenant, String expectedVersion, String filename, byte[] bytes) {
        check(mapper.lockTenant(tenant) != null, "当前租户尚未开通 QC 报告");
        Info current = latest(tenant);
        check(current.version().equals(expectedVersion), STALE);
        if (bytes == null && current.builtin()) return current;
        check(mapper.insert(tenant, filename, bytes, access.actor()) == 1, "报告模板保存失败");
        return latest(tenant);
    }
}
