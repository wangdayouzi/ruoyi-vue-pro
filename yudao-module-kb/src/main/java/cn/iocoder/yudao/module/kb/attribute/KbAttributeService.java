package cn.iocoder.yudao.module.kb.attribute;

import cn.iocoder.yudao.module.kb.dal.postgresql.KbAttributeMapper;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.framework.common.exception.ErrorCode;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.NodeType;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class KbAttributeService {

    private static final ErrorCode VERSION_CONFLICT = new ErrorCode(409, "文档已变化，请刷新属性后再保存");

    public enum Type { TEXT, TEXTAREA, NUMBER, DATE, SELECT, MULTISELECT, USER }

    public record Definition(long id, String code, String name, Type type, List<String> options,
                             boolean required, boolean enabled, int sortOrder) {
    }

    public record DefinitionInput(@Pattern(regexp = "(?:[a-z][a-z0-9_]{1,63})?") String code,
                                  @NotBlank @Size(max = 120) String name, @NotNull Type type,
                                  @NotNull @Size(max = 100) List<@NotBlank @Size(max = 120) String> options,
                                  boolean required, boolean enabled, int sortOrder) {
    }

    public record Metadata(long revision, List<Definition> definitions, Map<String, String> values,
                           List<String> labels, Map<String, String> labelColors) {
    }

    public record Update(@Positive long revision, @NotNull @Size(max = 200) Map<String, @Size(max = 5000) String> values,
                         @NotNull @Size(max = 30) List<@NotBlank @Size(max = 64) String> labels) {
    }

    private final KbAttributeMapper mapper;
    private final ObjectMapper json;
    private final KbNodeService nodes;
    private final KbSpaceService spaces;
    private final KbStore store;
    private final KbIdentityService identity;

    public List<Definition> definitions(Principal actor, long spaceId) {
        var space = spaces.get(actor, spaceId);
        if (!space.canManage() && !space.actions().contains(Action.VIEW)) {
            throw exception(NOT_FOUND);
        }
        return definitions(spaceId).stream().filter(definition -> space.canManage() || definition.enabled()).toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public void saveDefinition(Principal actor, long spaceId, DefinitionInput input) {
        if (store.space(spaceId, true) == null) throw exception(NOT_FOUND);
        if (!spaces.get(actor, spaceId).canManage()) throw exception(FORBIDDEN);
        List<String> options = input.options().stream().map(String::trim).distinct().toList();
        boolean optionType = input.type() == Type.SELECT || input.type() == Type.MULTISELECT;
        if (optionType && options.isEmpty() || !optionType && !options.isEmpty()) {
            throw invalidParamException("字段类型与选项不匹配");
        }
        List<Definition> fields = definitions(spaceId);
        String code = input.code() == null || input.code().isEmpty()
                ? nextCode(input.name(), fields) : input.code();
        Definition old = fields.stream().filter(field -> field.code().equals(code))
                .findFirst().orElse(null);
        if (old != null && old.type() != input.type() && Boolean.TRUE.equals(mapper.hasValues(old.id()))) {
            throw invalidParamException("已有历史值，请新建字段编码");
        }
        mapper.upsertDefinition(spaceId, code, input.name().trim(),
                input.type().name(), write(options), input.required(), input.enabled(), input.sortOrder());
        mapper.queueSpace(spaceId);
        store.audit(actor.userId(), auditOrg(actor), spaceId, "ATTRIBUTE_DEFINITION_UPDATED");
    }

    private static String nextCode(String name, List<Definition> fields) {
        String base = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (base.isEmpty()) {
            base = "field";
        } else if (base.length() < 2 || !Character.isLetter(base.charAt(0))) {
            base = "field_" + base;
        }
        Set<String> used = fields.stream().map(Definition::code).collect(Collectors.toSet());
        String code = base.substring(0, Math.min(64, base.length()));
        for (int number = 2; used.contains(code); number++) {
            String suffix = "_" + number;
            code = base.substring(0, Math.min(64 - suffix.length(), base.length())) + suffix;
        }
        return code;
    }

    public Metadata metadata(Principal actor, long nodeId) {
        var node = nodes.require(actor, nodeId, Action.VIEW);
        if (node.type() != NodeType.DOCUMENT) throw exception(NOT_FOUND);
        Map<String, String> labelColors = new LinkedHashMap<>();
        List<String> names = mapper.labels(nodeId).stream().map(label -> {
            if (label.color() != null) labelColors.put(label.name(), label.color());
            return label.name();
        }).toList();
        return new Metadata(node.revision(), definitions(node.spaceId()).stream().filter(Definition::enabled).toList(),
                values(nodeId), names, labelColors);
    }

    @Transactional(rollbackFor = Exception.class)
    public void update(Principal actor, long nodeId, Update input) {
        var node = nodes.requireLocked(actor, nodeId, Action.EDIT);
        if (node.type() != NodeType.DOCUMENT) throw exception(NOT_FOUND);
        if (node.revision() != input.revision()) throw exception(VERSION_CONFLICT);
        Map<String, Definition> definitions = new LinkedHashMap<>();
        definitions(node.spaceId()).stream().filter(Definition::enabled)
                .forEach(definition -> definitions.put(definition.code(), definition));
        if (!definitions.keySet().containsAll(input.values().keySet())) {
            throw invalidParamException("属性未定义或已停用");
        }
        for (var value : input.values().entrySet()) {
            Definition definition = definitions.get(value.getKey());
            if (value.getValue() == null || value.getValue().isBlank()) {
                if (definition.required() && !node.draft()) {
                    throw invalidParamException("属性 {} 为必填", definition.name());
                }
                mapper.deleteValue(nodeId, definition.id());
            } else {
                String normalized = normalize(definition, value.getValue());
                mapper.upsertValue(nodeId, definition.id(), normalized);
            }
        }
        mapper.clearLabels(nodeId);
        for (String label : input.labels().stream().map(String::trim).distinct().toList()) {
            mapper.ensureLabel(node.spaceId(), label);
            mapper.linkLabel(nodeId, node.spaceId(), label);
        }
        if (!node.draft()) mapper.queueNode(nodeId);
        mapper.bumpRevision(nodeId);
        store.auditNode(actor.userId(), auditOrg(actor), node.spaceId(), nodeId, "DOCUMENT_METADATA_UPDATED");
    }

    public void assertPublishable(long nodeId, long spaceId) {
        Map<String, String> values = values(nodeId);
        for (Definition definition : definitions(spaceId)) {
            if (definition.enabled() && definition.required() && !values.containsKey(definition.code())) {
                throw invalidParamException("发布前请填写属性 {}", definition.name());
            }
        }
    }

    public Map<Long, List<String>> pageLabels(List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return mapper.pageLabels(ids).stream().collect(Collectors.groupingBy(KbAttributeMapper.DocumentLabel::nodeId,
                Collectors.mapping(KbAttributeMapper.DocumentLabel::name, Collectors.toList())));
    }

    public Map<Long, Map<String, String>> pageValues(List<Long> ids) {
        Map<Long, Map<String, String>> result = new LinkedHashMap<>();
        if (!ids.isEmpty()) {
            mapper.pageValues(ids).forEach(row -> result.computeIfAbsent(row.nodeId(), key -> new LinkedHashMap<>())
                    .put(row.code(), row.value()));
        }
        return result;
    }

    public Map<String, String> values(long nodeId) {
        Map<String, String> values = new LinkedHashMap<>();
        mapper.values(nodeId).forEach(row -> values.put(row.code(), row.value()));
        return values;
    }

    public List<String> labels(long nodeId) {
        return mapper.labelNames(nodeId);
    }

    private List<Definition> definitions(long spaceId) {
        return mapper.definitions(spaceId).stream().map(row -> new Definition(row.id(), row.code(), row.name(),
                Type.valueOf(row.type()), read(row.options()), row.required(), row.enabled(), row.sortOrder())).toList();
    }

    private String normalize(Definition definition, String original) {
        String value = original.trim();
        try {
            return switch (definition.type()) {
                case TEXT, TEXTAREA -> original;
                case NUMBER -> {
                    BigDecimal number = new BigDecimal(value);
                    if (number.precision() > 50 || Math.abs((long) number.scale()) > 50) throw new IllegalArgumentException();
                    yield number.stripTrailingZeros().toPlainString();
                }
                case DATE -> LocalDate.parse(value).toString();
                case SELECT -> {
                    if (!definition.options().contains(value)) throw new IllegalArgumentException();
                    yield value;
                }
                case MULTISELECT -> {
                    List<String> selected = List.copyOf(new LinkedHashSet<>(read(value)));
                    if (selected.isEmpty() || !definition.options().containsAll(selected)) throw new IllegalArgumentException();
                    yield write(selected);
                }
                case USER -> {
                    long userId = Long.parseLong(value);
                    if (userId <= 0 || !identity.enabledAccount(userId) || identity.resolve(userId).organizations().isEmpty()) {
                        throw new IllegalArgumentException();
                    }
                    yield Long.toString(userId);
                }
            };
        } catch (RuntimeException invalid) {
            throw invalidParamException("属性 {} 的值不符合其类型或选项", definition.name());
        }
    }

    private List<String> read(String value) {
        try {
            return json.readValue(value, new TypeReference<List<String>>() {});
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalArgumentException("无效选项", invalid);
        }
    }

    private String write(List<String> values) {
        try {
            return json.writeValueAsString(values);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private Long auditOrg(Principal actor) {
        return actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null;
    }
}
