package cn.iocoder.yudao.module.kb.space;

import cn.iocoder.yudao.module.kb.attribute.KbAttributeService;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.content.KbDocumentService;
import cn.iocoder.yudao.module.kb.content.KbMarkdown;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.DocumentType;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.NodeType;
import cn.iocoder.yudao.module.kb.review.KbReviewService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class KbTemplateService {

    private final KbTemplateStore templates;
    private final KbSpaceService spaces;
    private final KbStore store;
    private final KbNodeService nodes;
    private final KbAttributeService attributes;
    private final KbReviewService reviews;
    private final KbDocumentService documents;
    private final ObjectMapper json;

    public record Folder(long id, Long parentId, String title) {
    }

    public record Configuration(List<Folder> folders, List<KbAttributeService.DefinitionInput> attributes,
                                List<KbReviewService.RuleInput> reviews,
                                List<KbDocumentService.NumberRuleInput> numbers,
                                List<Starter> documents) {
        public Configuration {
            documents = documents == null ? List.of() : List.copyOf(documents);
        }
    }

    public record Starter(@NotBlank @Size(max = 255) String title,
                          @NotBlank @Size(max = 100_000) String body) {
    }

    public record Save(@NotBlank @Size(max = 120) String name, @Size(max = 500) String description,
                       boolean enabled, int sortOrder, @NotNull @Pattern(regexp = KbStore.COVER_PATTERN) String cover,
                       @NotNull @Size(max = 30) List<@NotNull @Valid Starter> documents) {
    }

    public record Details(KbTemplateStore.Template template, List<Starter> documents) {
    }

    public List<KbStore.Organization> managementOrganizations(Principal actor) {
        return spaces.creationOrganizations(actor).stream()
                .filter(org -> actor.platformAdmin() || actor.administeredOrganizations().contains(org.id())).toList();
    }

    public List<KbTemplateStore.Template> list(Principal actor, long orgId, boolean onlyEnabled) {
        if (onlyEnabled) requireCreationOrganization(actor, orgId);
        else requireOrganization(actor, orgId);
        return templates.list(orgId, onlyEnabled);
    }

    public Details get(Principal actor, long orgId, long id) throws JsonProcessingException {
        requireOrganization(actor, orgId);
        var stored = templates.get(orgId, id, false);
        if (stored == null) throw exception(NOT_FOUND);
        return new Details(stored.template(), json.readValue(stored.configuration(), Configuration.class).documents());
    }

    @Transactional(rollbackFor = Exception.class)
    public long save(Principal actor, long orgId, Long id, Save input) throws JsonProcessingException {
        requireOrganization(actor, orgId);
        int size = input.documents().stream().mapToInt(document -> document.body().length()).sum();
        if (size > 1_000_000) {
            throw invalidParamException("模板 Markdown 正文总长度不能超过 100 万字");
        }
        input.documents().forEach(document -> KbMarkdown.validate(document.body(), image -> {
            throw invalidParamException("模板正文暂不支持图片");
        }));
        List<Starter> starters = input.documents().stream().map(document -> new Starter(document.title().trim(),
                document.body())).toList();
        if (starters.stream().anyMatch(document -> KbMarkdown.text(document.body()).isBlank())) {
            throw invalidParamException("模板文档正文不能为空");
        }
        var configuration = new Configuration(List.of(), List.of(), List.of(), List.of(), starters);
        if (id != null) {
            var stored = templates.get(orgId, id, true);
            if (stored == null) throw exception(NOT_FOUND);
            var previous = json.readValue(stored.configuration(), Configuration.class);
            configuration = new Configuration(previous.folders(), previous.attributes(), previous.reviews(),
                    previous.numbers(), starters);
        }
        var template = new KbTemplateStore.Template(id == null ? 0 : id, input.name().trim(),
                input.description() == null ? "" : input.description().trim(), input.enabled(), input.sortOrder(), input.cover());
        String value = json.writeValueAsString(configuration);
        try {
            if (id == null) return templates.insert(orgId, template, value, actor.userId());
            templates.update(orgId, template, value);
            return id;
        } catch (DuplicateKeyException duplicate) {
            throw invalidParamException("该组织已有同名模板");
        }
    }

    public void rename(Principal actor, long orgId, long id, String name) {
        requireOrganization(actor, orgId);
        try {
            if (!templates.rename(orgId, id, name.trim())) {
                throw exception(NOT_FOUND);
            }
        } catch (DuplicateKeyException duplicate) {
            throw invalidParamException("该组织已有同名模板");
        }
    }

    public void delete(Principal actor, long orgId, long id) {
        requireOrganization(actor, orgId);
        if (!templates.delete(orgId, id)) {
            throw exception(NOT_FOUND);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public long snapshot(Principal actor, long spaceId,
                                       String name) throws JsonProcessingException {
        if (store.space(spaceId, true) == null) throw exception(NOT_FOUND);
        var space = spaces.get(actor, spaceId);
        requireOrganization(actor, space.orgId());
        if (!space.canManage() || !space.actions().contains(Action.VIEW)) throw exception(FORBIDDEN);
        List<Folder> folders = new ArrayList<>();
        var eligible = new HashSet<Long>();
        List<KbNodeService.NodeView> pending = new ArrayList<>(nodes.tree(actor, spaceId).nodes().stream()
                .filter(node -> node.type() == NodeType.FOLDER).toList());
        if (pending.size() > 1000) throw invalidParamException("模板最多保存 1000 个文件夹");
        while (!pending.isEmpty()) {
            int before = pending.size();
            pending.removeIf(node -> {
                if (node.parentId() != null && !eligible.contains(node.parentId())) return false;
                folders.add(new Folder(node.id(), node.parentId(), node.title()));
                eligible.add(node.id());
                return true;
            });
            if (before == pending.size()) break;
        }
        var fields = attributes.definitions(actor, spaceId).stream()
                .map(field -> new KbAttributeService.DefinitionInput(field.code(), field.name(), field.type(),
                        field.options(), field.required(), field.enabled(), field.sortOrder())).toList();
        var cycles = reviews.listRules(actor, spaceId).stream()
                .filter(rule -> rule.folderId() == null || eligible.contains(rule.folderId()))
                .map(rule -> new KbReviewService.RuleInput(rule.folderId(), rule.intervalMonths(),
                        rule.remindDays(), rule.enabled())).toList();
        var numbers = documents.numberRules(actor, spaceId).stream()
                .filter(rule -> rule.folderId() == null || eligible.contains(rule.folderId()))
                .map(rule -> new KbDocumentService.NumberRuleInput(rule.folderId(), rule.prefix(), rule.width(), 1)).toList();
        try {
            var template = new KbTemplateStore.Template(0, name.trim(), space.description(), true, 0, space.cover());
            long id = templates.insert(space.orgId(), template,
                    json.writeValueAsString(new Configuration(folders, fields, cycles, numbers, List.of())), actor.userId());
            audit(actor, spaceId, "TEMPLATE_CREATED");
            return id;
        } catch (DuplicateKeyException duplicate) {
            throw invalidParamException("该组织已有同名模板");
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public long createSpace(Principal actor, long templateId,
                                           KbSpaceService.Create creation) throws JsonProcessingException {
        long orgId = spaces.creationOrganization(actor, creation.orgId()).id();
        store.lockOrganization(orgId);
        var previous = store.existingRequest(actor.userId(), creation.requestId());
        if (previous != null) {
            boolean sameTemplate = templates.wasApplied(previous.id(), templateId);
            if (!sameTemplate || previous.orgId() != orgId) throw invalidParamException("创建请求已用于其他知识库");
            return previous.id();
        }
        var template = templates.get(orgId, templateId, true);
        if (template == null || !template.template().enabled()) throw exception(NOT_FOUND);
        var config = json.readValue(template.configuration(), Configuration.class);
        long id = spaces.create(actor, creation);
        Map<Long, Long> mapped = new HashMap<>();
        for (var folder : config.folders()) {
            long target = nodes.createFolder(actor, new KbNodeService.Create(id, mapped.get(folder.parentId()),
                    folder.title(), UUID.randomUUID()));
            mapped.put(folder.id(), target);
        }
        for (var field : config.attributes()) attributes.saveDefinition(actor, id, field);
        for (var rule : config.reviews()) reviews.saveRule(actor, id,
                new KbReviewService.RuleInput(mapped.get(rule.folderId()), rule.intervalMonths(), rule.remindDays(), rule.enabled()));
        for (var rule : config.numbers()) documents.numberRule(actor, id,
                new KbDocumentService.NumberRuleInput(mapped.get(rule.folderId()), rule.prefix(), rule.width(), rule.nextNumber()));
        if (!config.documents().isEmpty()) {
            boolean publish = nodes.tree(actor, id).rootActions().contains(Action.PUBLISH)
                    && config.attributes().stream().noneMatch(field -> field.enabled() && field.required());
            for (var document : config.documents()) {
                documents.create(actor, new KbDocumentService.Create(id, null, document.title(), UUID.randomUUID(),
                        DocumentType.RICH_TEXT, document.body(), null, publish));
            }
        }
        templates.recordApplication(id, templateId);
        audit(actor, id, "TEMPLATE_APPLIED");
        return id;
    }

    private void requireOrganization(Principal actor, long orgId) {
        if (managementOrganizations(actor).stream().noneMatch(org -> org.id() == orgId)) throw exception(FORBIDDEN);
    }

    private void requireCreationOrganization(Principal actor, long orgId) {
        if (spaces.creationOrganizations(actor).stream().noneMatch(org -> org.id() == orgId)) throw exception(FORBIDDEN);
    }

    private void audit(Principal actor, long spaceId, String action) {
        store.audit(actor.userId(), actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null,
                spaceId, action);
    }

}
