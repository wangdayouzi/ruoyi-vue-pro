package cn.iocoder.yudao.module.quality.service.review;

import cn.iocoder.yudao.module.quality.dal.postgresql.QualityProjectNumberMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityProjectNumberMapper.Project;
import cn.iocoder.yudao.module.quality.domain.QualityReportNumber;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;
import static cn.iocoder.yudao.module.quality.domain.QualityReportNumber.MAX_SERIAL;

/** 同一租户、同一文字项目号仅有一个计数。发号、设置期初和调整编号共用行锁和校验。 */
@Service
@RequiredArgsConstructor
public class QualityProjectNumberService {
    private final QualityProjectNumberMapper counters;
    private final QualityAccess access;

    record Counter(Project project, int lastNo, boolean issued, boolean created) {
        String baseId() {
            return project.baseId();
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String issue(String baseId) {
        Counter current = lock(baseId);
        check(current.lastNo() < MAX_SERIAL, "该项目已发至 P999，请联系管理员");
        int next = current.lastNo() + 1;
        update(current, next);
        return new QualityReportNumber(current.baseId(), next).toString();
    }

    Counter read(String baseId) {
        Project project = project(baseId);
        Integer lastNo = counters.selectLastNo(project);
        return checked(project, lastNo == null ? 0 : lastNo, false);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Counter lock(String baseId) {
        Project project = project(baseId);
        boolean created = counters.insertIfAbsent(project) == 1;
        Integer lastNo = counters.lockCounter(project);
        check(lastNo != null, "项目计数异常，请刷新后重试");
        // 等待并发提交后再读实发号，避免使用取得行锁之前的旧快照。
        return checked(project, lastNo, created);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void update(Counter current, int lastNo) {
        check(lastNo >= 0 && lastNo <= MAX_SERIAL && (!current.issued() || lastNo > current.lastNo()),
                "项目已发号后，末号必须递增且不能超过 P999");
        writeCounter(current, lastNo);
    }

    void checkShiftTargets(Counter current, List<String> targets) {
        String conflict = counters.selectShiftConflict(current.project(), targets);
        check(conflict == null, "目标编号已占用，请核对 " + conflict);
    }

    /** 仅供已锁定该项目、且整批报告改号完成后的事务调用。常规发号仍禁止回退。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void updateAfterShift(Counter current, int lastNo) {
        check(current.issued() && lastNo > 0 && lastNo <= MAX_SERIAL && lastNo != current.lastNo(),
                "调整后的项目末号无效");
        check(checked(current.project(), lastNo, false).issued(), "项目已发号报告发生变化，请重新预览");
        writeCounter(current, lastNo);
    }

    private void writeCounter(Counter current, int lastNo) {
        check(counters.updateLastNo(current.project(), current.lastNo(), lastNo) == 1, "项目末号已变化，请重新核对");
    }

    private Project project(String baseId) {
        String number = QualityReportNumber.projectNumber(baseId);
        long tenantId = access.tenant();
        check(counters.isEnabled(tenantId), "当前租户尚未开通 QC 报告");
        return new Project(tenantId, number);
    }

    private Counter checked(Project project, int lastNo, boolean created) {
        String latest = counters.selectLatestReportNo(project);
        if (latest != null) {
            var number = QualityReportNumber.parse(latest);
            check(number.baseId().equals(project.baseId()) && number.serial() <= lastNo,
                    "项目末号与已发报告不一致，请核对项目编号及计数");
        }
        return new Counter(project, lastNo, latest != null, created);
    }
}
