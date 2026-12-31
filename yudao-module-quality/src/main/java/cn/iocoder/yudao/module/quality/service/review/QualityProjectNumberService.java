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

    record Counter(Project project, int lastNo, int maxIssuedNo, boolean created) {
        String baseId() {
            return project.baseId();
        }

        boolean issued() {
            return maxIssuedNo > 0;
        }

        void checkLastNo(int value) {
            check(value >= 0 && value <= MAX_SERIAL, "项目末号应在 0 至 999 之间");
            check(value >= maxIssuedNo, "调整后末号不能小于已发最大序号 " + maxIssuedNo + "（含作废报告）");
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
    public Counter update(Counter current, int lastNo) {
        current.checkLastNo(lastNo);
        writeCounter(current, lastNo);
        return new Counter(current.project(), lastNo, current.maxIssuedNo(), current.created());
    }

    void checkShiftTargets(Counter current, List<String> targets) {
        String conflict = counters.selectShiftConflict(current.project(), targets);
        check(conflict == null, "目标编号已占用，请核对 " + conflict);
    }

    /** 整批报告改号后，以新的已发最大序号校验项目末号。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Counter updateAfterShift(Counter current, int lastNo) {
        check(current.issued() && lastNo > 0 && lastNo <= MAX_SERIAL && lastNo != current.lastNo(),
                "调整后的项目末号无效");
        Counter shifted = checked(current.project(), lastNo, false);
        check(shifted.issued(), "项目已发号报告发生变化，请重新预览");
        writeCounter(current, lastNo);
        return shifted;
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
        if (latest == null) return new Counter(project, lastNo, 0, created);
        var number = QualityReportNumber.parse(latest);
        check(number.baseId().equals(project.baseId()) && number.serial() <= lastNo,
                "项目末号与已发报告不一致，请核对项目编号及计数");
        return new Counter(project, lastNo, number.serial(), created);
    }
}
