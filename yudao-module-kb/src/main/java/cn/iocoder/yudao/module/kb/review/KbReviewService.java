package cn.iocoder.yudao.module.kb.review;

import cn.iocoder.yudao.module.kb.dal.postgresql.KbReviewMapper;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.system.api.dingtalk.DingTalkNotificationQueue;
import cn.iocoder.yudao.module.system.api.dingtalk.dto.DingTalkMessageSendReqDTO;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.Node;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.NodeType;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
@Slf4j
public class KbReviewService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private final KbReviewMapper mapper;
    private final KbNodeService nodes;
    private final KbNodeStore nodeStore;
    private final KbDocumentStore documents;
    private final KbSpaceService spaces;
    private final KbStore store;
    private final KbIdentityService identity;
    private final DingTalkNotificationQueue notificationQueue;

    static final String NOTIFICATION_TYPE = "kb-periodic-review";

    public record Reminder(long nodeId, long ruleId, long revision, LocalDate dueDate, long userId) {
        String businessId() {
            return nodeId + ":" + ruleId + ":" + revision + ":" + dueDate + ":" + userId;
        }
    }

    public enum Result { VALID, PENDING, REPLACED, ABOLISHED }

    public record Rule(long id, Long folderId, int intervalMonths, int remindDays, boolean enabled, long revision,
                       Long reminderUserId, String reminderUserName) {
    }

    public record RuleInput(@Positive Long folderId, @Min(1) @Max(120) int intervalMonths,
                            @Min(0) @Max(365) int remindDays, boolean enabled, @Positive Long reminderUserId) {
        public RuleInput(Long folderId, int intervalMonths, int remindDays, boolean enabled) {
            this(folderId, intervalMonths, remindDays, enabled, null);
        }
    }

    public record Submit(@NotNull Result result, @Size(max = 2000) String remark) {
    }

    public record Review(long id, Result result, String remark, long reviewedBy, LocalDate reviewedOn, String reviewerName) {
    }

    public record Summary(long nodeId, long spaceId, String title, String number, Result status, LocalDate dueDate,
                          boolean overdue, boolean reminding, Long ruleId, Long ruleRevision) {
    }

    public List<Rule> listRules(Principal actor, long spaceId) {
        checkAdmin(actor, spaceId);
        return rules(spaceId);
    }

    @Transactional(rollbackFor = Exception.class)
    public void saveRule(Principal actor, long spaceId, RuleInput input) {
        if (store.space(spaceId, true) == null) throw exception(NOT_FOUND);
        checkAdmin(actor, spaceId);
        if (input.folderId() != null) {
            Node folder = nodes.require(actor, input.folderId(), Action.VIEW);
            if (folder.spaceId() != spaceId || folder.parentId() != null || folder.type() != NodeType.FOLDER) {
                throw invalidParamException("仅能在本库一级目录设置覆盖规则");
            }
        }
        if (input.reminderUserId() != null) {
            var recipient = identity.resolve(input.reminderUserId());
            if (input.folderId() == null) spaces.get(recipient, spaceId);
            else nodes.require(recipient, input.folderId(), Action.VIEW);
        }
        mapper.saveRule(spaceId, input.folderId(), input.intervalMonths(),
                input.remindDays(), input.enabled(), input.reminderUserId());
        store.audit(actor.userId(), auditOrg(actor), spaceId, "REVIEW_RULE_UPDATED");
    }

    public Summary summary(Principal actor, long nodeId) {
        return summarize(publishedNode(actor, nodeId, Action.VIEW), LocalDate.now(BUSINESS_ZONE));
    }

    public List<Review> history(Principal actor, long nodeId) {
        publishedNode(actor, nodeId, Action.VIEW);
        return records(nodeId);
    }

    @Transactional(rollbackFor = Exception.class)
    public void submit(Principal actor, long nodeId, Submit input) {
        if ((input.result() == Result.REPLACED || input.result() == Result.ABOLISHED)
                && (input.remark() == null || input.remark().isBlank())) {
            throw invalidParamException("替代或作废需要填写原因");
        }
        Node node = nodes.requireLocked(actor, nodeId, Action.EDIT);
        if (node.draft() || node.type() != NodeType.DOCUMENT) throw exception(NOT_FOUND);
        mapper.submit(nodeId, input.result().name(), input.remark() == null ? "" : input.remark().trim(),
                actor.userId(), LocalDate.now(BUSINESS_ZONE));
        documents.index(nodeId);
        store.auditNode(actor.userId(), auditOrg(actor), node.spaceId(), nodeId, "DOCUMENT_REVIEW_SUBMITTED");
    }

    public List<Summary> workbench(Principal actor, Long spaceId, boolean onlyDue) {
        LocalDate today = LocalDate.now(BUSINESS_ZONE);
        List<Long> scope = spaceId == null ? List.copyOf(spaces.readableSpaceIds(actor)) : List.of(spaceId);
        List<Summary> rows = new ArrayList<>();
        for (long current : scope) {
            for (var view : nodes.tree(actor, current).nodes()) {
                if (view.type() != NodeType.DOCUMENT) continue;
                Node node = nodeStore.find(view.id());
                if (node == null || node.draft() || node.recycledAt() != null) continue;
                Summary summary = summarize(node, today);
                if (summary != null && (!onlyDue || summary.overdue() || summary.reminding())) rows.add(summary);
            }
        }
        return rows.stream().sorted(Comparator.comparing(Summary::dueDate,
                Comparator.nullsLast(Comparator.naturalOrder())).thenComparingLong(Summary::nodeId)).toList();
    }

    @Scheduled(cron = "${yudao.kb.review-cron:-}", zone = "Asia/Shanghai")
    public void generateReminders() {
        LocalDate today = LocalDate.now(BUSINESS_ZONE);
        List<Long> published = mapper.reminderCandidates();
        for (long nodeId : published) {
            Node node = nodeStore.find(nodeId);
            if (node == null) continue;
            try {
                Rule rule = effectiveRule(node);
                if (rule == null || !rule.enabled() || rule.reminderUserId() == null) continue;
                Summary summary = summarize(node, today, rule);
                if (summary != null && summary.reminding()) {
                    var actor = identity.resolve(rule.reminderUserId());
                    publishedNode(actor, nodeId, Action.VIEW);
                    mapper.createReminder(nodeId, summary.ruleId(), summary.ruleRevision(),
                summary.dueDate(), actor.userId());
                    enqueueReminder(new Reminder(nodeId, rule.id(), rule.revision(), summary.dueDate(), actor.userId()),
                            summary.title());
                }
            } catch (ServiceException noAccess) {
                // Removed or disabled recipients must not receive a reminder.
            }
        }
    }

    private void enqueueReminder(Reminder reminder, String title) {
        Long tenantId = identity.tenantId(reminder.userId());
        if (tenantId == null || tenantId <= 0) {
            log.warn("知识库审阅提醒缺少收件人租户，文档={}，用户={}", reminder.nodeId(), reminder.userId());
            return;
        }
        String businessId = reminder.businessId();
        try {
            TenantUtils.execute(tenantId, () -> {
                if (notificationQueue.exists(businessId, NOTIFICATION_TYPE, null)) return;
                var request = new DingTalkMessageSendReqDTO();
                request.setRequestId("kb-review:" + UUID.nameUUIDFromBytes(businessId.getBytes(StandardCharsets.UTF_8)));
                request.setBusinessId(businessId);
                request.setTemplateCode("kb_periodic_review");
                request.setUserIds(List.of(reminder.userId()));
                request.setParams(Map.of("documentTitle", title, "dueDate", reminder.dueDate().toString()));
                notificationQueue.enqueue(request, LocalDateTime.now(BUSINESS_ZONE), null, NOTIFICATION_TYPE);
            });
        } catch (RuntimeException failure) {
            log.warn("知识库审阅提醒入队失败，文档={}，用户={}，原因={}",
                    reminder.nodeId(), reminder.userId(), failure.getClass().getSimpleName());
        }
    }

    boolean reminderApplicable(String businessId) {
        if (businessId == null) return false;
        String[] key = businessId.split(":");
        if (key.length != 5) return false;
        try {
            long userId = Long.parseLong(key[4]);
            Long tenantId = TenantContextHolder.getTenantId();
            if (tenantId == null || !Objects.equals(tenantId, identity.tenantId(userId))) return false;
            var actor = identity.resolve(userId);
            Node node = publishedNode(actor, Long.parseLong(key[0]), Action.VIEW);
            Rule rule = effectiveRule(node);
            if (rule == null || !Long.valueOf(actor.userId()).equals(rule.reminderUserId())) return false;
            Summary summary = summarize(node, LocalDate.now(BUSINESS_ZONE), rule);
            return summary != null && summary.reminding()
                    && new Reminder(node.id(), rule.id(), rule.revision(), summary.dueDate(), actor.userId())
                    .businessId().equals(businessId);
        } catch (NumberFormatException | ServiceException ignored) {
            return false;
        }
    }

    public List<Summary> reminders(Principal actor, long spaceId) {
        spaces.get(actor, spaceId);
        var pending = mapper.reminders(actor.userId(), spaceId);
        if (pending.isEmpty()) return List.of();
        var ownReminders = new java.util.HashSet<>(pending);
        return workbench(actor, spaceId, true).stream().filter(Summary::reminding)
                .filter(item -> ownReminders.contains(new Reminder(item.nodeId(), item.ruleId(),
                        item.ruleRevision(), item.dueDate(), actor.userId()))).toList();
    }

    private Summary summarize(Node node, LocalDate today) {
        return summarize(node, today, effectiveRule(node));
    }

    private Summary summarize(Node node, LocalDate today, Rule rule) {
        KbDocumentStore.Document document = documents.document(node.id());
        if (document == null || document.publishedAt() == null) return null;
        List<Review> records = records(node.id());
        Result result = records.isEmpty() ? null : records.get(0).result();
        LocalDate due = null;
        if (rule != null && rule.enabled() && result != Result.REPLACED && result != Result.ABOLISHED) {
            LocalDate base = records.stream().filter(review -> review.result() == Result.VALID).map(Review::reviewedOn)
                    .findFirst().orElse(document.publishedAt().atZone(BUSINESS_ZONE).toLocalDate());
            due = base.plusMonths(rule.intervalMonths());
        }
        return new Summary(node.id(), node.spaceId(), node.title(), document.number(), result, due, due != null && due.isBefore(today),
                due != null && !today.isBefore(due.minusDays(rule.remindDays())),
                rule == null ? null : rule.id(), rule == null ? null : rule.revision());
    }

    private Rule effectiveRule(Node node) {
        long root = rootFolder(node);
        List<Rule> rules = rules(node.spaceId());
        return rules.stream().filter(item -> item.folderId() != null && item.folderId() == root)
                .findFirst().orElseGet(() -> rules.stream().filter(item -> item.folderId() == null).findFirst().orElse(null));
    }

    private Node publishedNode(Principal actor, long id, Action action) {
        Node node = nodes.require(actor, id, action);
        if (node.draft() || node.type() != NodeType.DOCUMENT) throw exception(NOT_FOUND);
        return node;
    }

    private List<Rule> rules(long spaceId) {
        return mapper.rules(spaceId);
    }

    private List<Review> records(long nodeId) {
        return mapper.records(nodeId);
    }

    private long rootFolder(Node node) {
        while (node.parentId() != null) {
            Node parent = nodeStore.find(node.parentId());
            if (parent == null || parent.spaceId() != node.spaceId()) throw exception(NOT_FOUND);
            node = parent;
        }
        return node.type() == NodeType.FOLDER ? node.id() : -1;
    }

    private void checkAdmin(Principal actor, long spaceId) {
        if (!spaces.get(actor, spaceId).canManage()) throw exception(FORBIDDEN);
    }

    private Long auditOrg(Principal actor) {
        return actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null;
    }
}
