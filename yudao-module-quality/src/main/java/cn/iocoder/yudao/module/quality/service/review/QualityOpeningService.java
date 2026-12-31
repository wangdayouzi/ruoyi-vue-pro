package cn.iocoder.yudao.module.quality.service.review;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityFileMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityReviewMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityReviewMapper.NumberedReview;
import cn.iocoder.yudao.module.quality.domain.QualityReportNumber;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.review.QualityProjectNumberService.Counter;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.*;
import static cn.iocoder.yudao.module.quality.domain.QualityReportNumber.MAX_SERIAL;

/** 编号设置。尚未发号时可直接设置期初，发号后必须预览并核对调整范围。 */
@Service
@RequiredArgsConstructor
public class QualityOpeningService {
    private final QualityAccess access;
    private final QualityProjectNumberService numbers;
    private final QualityReviewMapper reviews;
    private final QualityFileMapper files;

    public record State(String baseId, int lastNo, int maxIssuedNo, boolean issued, String nextNo) {
        State(Counter counter) {
            this(counter.baseId(), counter.lastNo(), counter.maxIssuedNo(), counter.issued(),
                    next(counter.baseId(), counter.lastNo()));
        }
    }
    public record Command(String baseId, BigDecimal lastNo, Integer expectedLastNo) {}
    public record Request(String baseId, Integer expectedLastNo, BigDecimal lastNo,
                          String mode, String token, String reason, boolean confirmReuse) {}
    public record Change(long reviewId, String oldNo, String newNo, int versionNo, String status) {}
    public record Preview(String mode, int lastNo, String nextNo, int offset, String token, List<Change> changes) {}

    public void requireAdmin() {
        access.require("review:query");
        access.require("review:opening");
        if (!access.all("review")) throw new AccessDeniedException("仅允许有全部数据权限的 QC 管理员设置期初编号");
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public State get(String baseId) {
        requireAdmin();
        return new State(numbers.read(baseId));
    }

    @Transactional(rollbackFor = Exception.class)
    public State save(Command command) {
        requireAdmin();
        check(command != null, "请选择或输入项目号");
        int lastNo = input(command.lastNo(), 0);
        Counter current = numbers.lock(command.baseId());
        check(!current.issued(), "项目已发号，请重新选择项目并预览调整");
        String project = current.baseId();
        Counter updated = current;
        if (lastNo != current.lastNo()) {
            check(Objects.equals(current.lastNo(), command.expectedLastNo()), "期初编号已被其他人修改，请重新选择项目核对");
            updated = numbers.update(current, lastNo);
        }
        if (current.created() || lastNo != current.lastNo()) {
            String change = current.created() ? "设置为 " : "由 " + current.lastNo() + " 调整为 ";
            access.log("设置期初编号", project, null, null, project + " 历史最后序号" + change + lastNo);
        }
        return new State(updated);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Preview preview(Request request) {
        requireAdmin();
        check(request != null, "请选择已发号的项目");
        return plan(request, numbers.read(request.baseId()), false);
    }

    @Transactional(rollbackFor = Exception.class)
    public State adjust(Request request) {
        requireAdmin();
        check(request != null && filled(request.reason()) && request.reason().strip().length() <= 300,
                "请填写 1 至 300 个字符的调整原因");
        checkDocumentText(request.reason(), "调整原因");
        check(!"SHIFT".equals(request.mode()) || request.confirmReuse(),
                "请先核对线下报告和预留号，确认旧编号可能对应其他报告");
        // 先锁项目计数，再锁已发号报告。草稿不参与改号，等待中的新提交从调整后末号继续发号。
        Counter current = numbers.lock(request.baseId());
        Preview plan = plan(request, current, true);
        check(plan.token().equals(request.token()), "报告或编号已变化，请重新预览");
        String reason = request.reason().strip();
        String project = current.baseId();
        String action = "调整下一号";
        Counter updated;
        if (plan.changes().isEmpty()) {
            updated = numbers.update(current, plan.lastNo());
        } else {
            action = plan.offset() > 0 ? "整体顺延编号" : "整体前移编号";
            reason += "（已确认旧编号复用风险）";
            shift(project, plan, reason);
            updated = numbers.updateAfterShift(current, plan.lastNo());
        }
        access.log(action, project, null, null,
                project + " 末号 " + current.lastNo() + " → " + plan.lastNo()
                        + "，改号 " + plan.changes().size() + " 份，" + reason);
        return new State(updated);
    }

    private void shift(String project, Preview plan, String reason) {
        // 预览按旧号升序。前移从最小号开始，顺延从最大号开始，先腾出重叠的号码。
        List<Change> changes = plan.changes();
        boolean forward = plan.offset() > 0;
        long tenant = access.tenant();
        for (int i = 0; i < changes.size(); i++) {
            Change change = changes.get(forward ? changes.size() - 1 - i : i);
            try {
                check(reviews.changeNumber(tenant, project, change.reviewId(), change.oldNo(), change.newNo()) == 1,
                        "报告已变化，请重新预览");
            } catch (DuplicateKeyException ex) {
                throw invalidParamException("目标编号已占用，请核对 " + change.newNo());
            }
            access.log(forward ? "编号顺延" : "编号前移", project, change.reviewId(), null,
                    change.oldNo() + " → " + change.newNo() + "，" + reason);
        }
        files.invalidateReports(tenant, changes.stream().map(Change::reviewId).toList());
    }

    private Preview plan(Request request, Counter current, boolean lock) {
        check(current.issued(), "该项目尚未发号，请使用期初设置");
        check(Objects.equals(request.expectedLastNo(), current.lastNo()), "项目或当前末号已变化，请重新选择项目");
        boolean shift = "SHIFT".equals(request.mode());
        check(shift || "ADVANCE".equals(request.mode()), "请选择编号调整方式");
        int lastNo = input(request.lastNo(), shift ? 0 : 1);
        String project = current.baseId();
        List<NumberedReview> rows = List.of();
        List<Change> changes = new ArrayList<>();
        int offset = 0;
        if (shift) {
            rows = reviews.selectNumberedReviews(access.tenant(), project, lock);
            check(!rows.isEmpty(), "未找到已发号的报告，请核对发号记录");
            int previous = 0;
            for (NumberedReview row : rows) {
                var number = QualityReportNumber.parse(row.reportNo());
                check(project.equals(number.baseId()) && row.versionNo() > 0
                                && ("CONFIRMED".equals(row.status()) || "VOID".equals(row.status())),
                        "报告编号或版本异常，请核对项目报告");
                int serial = number.serial();
                check(serial > previous && serial <= current.lastNo(), "报告序号重复或超出项目末号，请核对");
                if (previous == 0) {
                    // 由首份实发编号计算差额，当前末号与预留的空号按同一差额平移。
                    offset = lastNo + 1 - serial;
                    check(offset != 0, "首份报告的编号已是 " + row.reportNo() + "，无需调整");
                    lastNo = current.lastNo() + offset;
                    check(lastNo <= MAX_SERIAL, "调整后项目末号超过 P999，请减小历史末号");
                }
                String target = new QualityReportNumber(project, serial + offset).toString();
                changes.add(new Change(row.id(), row.reportNo(), target, row.versionNo(), row.status()));
                previous = serial;
            }
            numbers.checkShiftTargets(current, changes.stream().map(Change::newNo).toList());
        } else {
            // 仅修改计数时只能收回末尾未发出的预留号，作废报告仍占号。
            current.checkLastNo(lastNo);
            check(lastNo != current.lastNo(), "调整后末号与当前末号相同，无需调整");
        }
        // 提交时重算，项目、操作员、已发号报告的版本或状态变化均使改号预览失效。
        String inputState = JsonUtils.toJsonString(List.of(access.tenant(), access.actor(),
                project, current.lastNo(), current.maxIssuedNo(), request.mode(), lastNo, rows));
        String token = UUID.nameUUIDFromBytes(inputState.getBytes(StandardCharsets.UTF_8)).toString();
        return new Preview(request.mode(), lastNo, next(project, lastNo), offset, token, List.copyOf(changes));
    }

    private static int input(BigDecimal value, int min) {
        check(value != null && value.compareTo(BigDecimal.valueOf(min)) >= 0
                        && value.compareTo(BigDecimal.valueOf(MAX_SERIAL - 1)) <= 0
                        && value.stripTrailingZeros().scale() <= 0,
                "请输入 " + min + " 至 " + (MAX_SERIAL - 1) + " 的整数");
        return value.intValueExact();
    }

    private static String next(String project, int lastNo) {
        return lastNo == MAX_SERIAL ? null : new QualityReportNumber(project, lastNo + 1).toString();
    }
}
