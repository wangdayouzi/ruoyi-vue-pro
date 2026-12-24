package cn.iocoder.yudao.module.pms.service.pm.project;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.system.api.dept.DeptApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

public final class PmFields {
    private PmFields() {}
    public record Option(String id, String name, boolean disabled) {}
    public record Field(String id, String name, String scope, String type, String required,
                        boolean selectedOnly, boolean disabled, List<Option> options, Object initial,
                        String help, boolean searchable, boolean exportable, boolean managerOnly) {}
    private static final Set<String> TYPES = Set.of("text","memo","number","integer","date","one","many","bool","user","dept");

    private static boolean key(String id) {
        return id != null && id.matches("[a-zA-Z][a-zA-Z0-9_-]{0,63}") && !Set.of("constructor","prototype").contains(id);
    }

    public static Map<String,Field> schema(String json, String old) {
        Map<String,Field> fields = new LinkedHashMap<>();
        if (json == null || json.isBlank()) json = "[]";
        if (json.length() > 100000) throw invalidParamException("字段定义过长");
        List<Field> list;
        try { list = JsonUtils.parseArray(json, Field.class); }
        catch (RuntimeException ex) { throw invalidParamException("字段定义格式不正确"); }
        if (list == null || list.size() > 100) throw invalidParamException("字段数量超限");
        Set<String> names = new HashSet<>();
        for (Field f : list) {
            if (f == null || !key(f.id) || fields.put(f.id,f) != null || f.name == null || f.name.isBlank()
                    || f.name.length()>80 || !names.add(f.scope+":"+f.name.trim())
                    || f.type == null || !TYPES.contains(f.type) || !("task".equals(f.scope) || "project".equals(f.scope))
                    || f.required == null || !Set.of("optional","create","review","done").contains(f.required)
                    || "project".equals(f.scope) && (f.selectedOnly || Set.of("review","done").contains(f.required)))
                throw invalidParamException("请检查字段名称、适用范围、必填时机和类型");
            if (Set.of("one","many").contains(f.type)) {
                Set<String> ids = new HashSet<>(), labels = new HashSet<>();
                if (f.options == null || f.options.isEmpty()) throw invalidParamException(f.name+" 缺少选项");
                for (Option o : f.options)
                    if (o == null || !key(o.id) || !ids.add(o.id) || o.name == null || o.name.isBlank() || !labels.add(o.name.trim()))
                        throw invalidParamException(f.name+" 选项无效或重复");
                if (!f.disabled && f.options.stream().allMatch(Option::disabled)) throw invalidParamException(f.name+" 缺少启用选项");
            }
            if (Set.of("user","dept").contains(f.type) && !empty(f.initial)) throw invalidParamException("人员及部门由建项时选择");
            if (f.managerOnly && (!empty(f.initial) || !"optional".equals(f.required)))
                throw invalidParamException("管理字段不可设置默认值或要求员工必填");
            if (!empty(f.initial)) check(f,f.initial,null);
        }
        if (old != null) for (Field before : schema(old,null).values()) {
            Field after=fields.get(before.id);
            if (after==null || !after.type.equals(before.type) || !after.scope.equals(before.scope)
                    || before.managerOnly!=after.managerOnly || before.selectedOnly!=after.selectedOnly || !before.required.equals(after.required)
                    || !"optional".equals(before.required) && !before.disabled && after.disabled
                    || before.options!=null && before.options.stream().anyMatch(o -> after.options==null ||
                    after.options.stream().noneMatch(a -> a.id.equals(o.id))))
                throw invalidParamException(before.name+" 请保留原字段、必填规则及选项标识，停用选项请使用开关");
        }
        return fields;
    }

    private static boolean empty(Object v) {
        return v==null || v instanceof String s && s.isBlank() || v instanceof List<?> l && l.isEmpty();
    }
    private static void check(Field f,Object v,Object old) {
        boolean ok;
        try {
            ok=switch (f.type) {
                case "text","memo" -> v instanceof String s && s.length()<=("text".equals(f.type)?255:5000)
                        && (!"text".equals(f.type) || !s.contains("\n"));
                case "integer" -> v instanceof Integer || v instanceof Long;
                case "number" -> v instanceof Number n && Double.isFinite(n.doubleValue());
                case "date" -> v instanceof String s && LocalDate.parse(s).toString().equals(s);
                case "bool" -> v instanceof Boolean;
                case "user","dept" -> (v instanceof Integer || v instanceof Long) && ((Number)v).longValue()>0;
                case "one" -> f.options.stream().anyMatch(o -> o.id.equals(v) && (!o.disabled || v.equals(old)));
                case "many" -> v instanceof List<?> l && new HashSet<>(l).size()==l.size() && l.stream().allMatch(x ->
                        f.options.stream().anyMatch(o -> o.id.equals(x) && (!o.disabled || old instanceof List<?> a && a.contains(x))));
                default -> false;
            };
        } catch (RuntimeException ex) { ok=false; }
        if (!ok) throw invalidParamException(f.name+" 格式或选项无效");
    }

    @SuppressWarnings("unchecked")
    public static String values(String schema,String scope,String keys,String original,String input,String stage,String title) {
        if (schema==null && input==null) return original;
        var fields=schema(schema,null);
        Map<String,Object> old, data;
        List<String> selected;
        try {
            old=original==null ? new HashMap<>() : JsonUtils.parseObject(original,Map.class);
            data=input==null ? new HashMap<>(old) : JsonUtils.parseObject(input,Map.class);
            selected=keys==null ? List.of() : JsonUtils.parseArray(keys,String.class);
            if (data==null || selected==null || !fields.keySet().containsAll(selected) || !fields.keySet().containsAll(data.keySet()))
                throw new IllegalArgumentException();
        } catch (RuntimeException ex) { throw invalidParamException("业务字段已变更，请刷新"); }
        for (Field f:fields.values()) {
            if (!scope.equals(f.scope) || f.selectedOnly && !selected.contains(f.id) || f.disabled) {
                if (!Objects.equals(data.get(f.id),old.get(f.id))) throw invalidParamException(f.name+" 不可填写");
                continue;
            }
            if ("create".equals(stage) && original==null && !empty(f.initial)) data.putIfAbsent(f.id,f.initial);
            Object value=data.get(f.id);
            if (empty(value)) {
                if (stage.equals(f.required) || "create".equals(f.required) && !empty(old.get(f.id)))
                    throw invalidParamException(title+" 请填写"+f.name);
            } else check(f,value,old.get(f.id));
        }
        return JsonUtils.toJsonString(data);
    }

    public static String visibleSchema(String json) {
        if (json==null) return null;
        return JsonUtils.toJsonString(schema(json,null).values().stream().filter(f->!f.managerOnly).toList());
    }
    public static String visibleValues(String json,String raw) {
        if (raw==null || json==null) return raw;
        var data=JsonUtils.parseObject(raw,Map.class);
        for (Field f:schema(json,null).values()) if (f.managerOnly) data.remove(f.id);
        return JsonUtils.toJsonString(data);
    }
    @SuppressWarnings("unchecked")
    public static String mergeInput(String json,String old,String input,boolean manager) {
        if (manager || json==null || input==null) return input;
        Map<String,Object> data=JsonUtils.parseObject(input,Map.class);
        Map<String,Object> prior=old==null?Map.of():JsonUtils.parseObject(old,Map.class);
        for (Field f:schema(json,null).values()) if (f.managerOnly) {
            if (data.containsKey(f.id)) throw invalidParamException("无权修改字段");
            if (prior.containsKey(f.id)) data.put(f.id,prior.get(f.id));
        }
        return JsonUtils.toJsonString(data);
    }


    public static String export(Map<String,Field> fields,String raw) {
        if (raw==null) return null;
        var data=JsonUtils.parseObject(raw,Map.class);
        StringJoiner result=new StringJoiner("\n");
        for (Field f:fields.values()) {
            Object v=data.get(f.id);
            if (!f.exportable || empty(v)) continue;
            if (Set.of("one","many").contains(f.type)) {
                List<?> selected=v instanceof List<?> list?list:List.of(v);
                v=String.join("、",f.options.stream().filter(o->selected.contains(o.id)).map(Option::name).toList());
            }
            result.add(f.name+"："+v);
        }
        return result.toString();
    }


    public record ImportValues(String values,String keys) {}
    public static ImportValues fromExcel(String json,String cell,boolean manager) {
        Map<String,Object> data=new LinkedHashMap<>();
        List<String> selected=new ArrayList<>();
        var fields=schema(json,null).values();
        if (cell!=null && !cell.isBlank()) for (String line:cell.split("\\R")) {
            if (line.isBlank()) continue;
            var parts=line.split("[：:]",2);
            if (parts.length!=2) throw invalidParamException("业务字段每行填写字段名和冒号分隔的值");
            var f=fields.stream().filter(x->!x.disabled && (manager || !x.managerOnly) && x.scope.equals("task")
                    && x.name.equals(parts[0].trim())).findFirst().orElseThrow(()->invalidParamException("字段不可用"));
            if (data.containsKey(f.id)) throw invalidParamException("重复字段 "+f.name);
            if (f.selectedOnly) selected.add(f.id);
            String raw=parts[1].trim();
            Object value;
            try {
                value=switch(f.type) {
                    case "integer","dept","user" -> Long.valueOf(raw);
                    case "number" -> new BigDecimal(raw);
                    case "bool" -> switch(raw) {
                        case "是","true" -> true;
                        case "否","false" -> false;
                        default -> throw new IllegalArgumentException();
                    };
                    case "one","many" -> {
                        var labels="one".equals(f.type)?List.of(raw):Arrays.asList(raw.split("、"));
                        var ids=labels.stream().map(label->f.options.stream().filter(o->!o.disabled && o.name.equals(label.trim()))
                                .findFirst().orElseThrow().id).toList();
                        yield f.type.equals("one")?ids.get(0):ids;
                    }
                    default -> raw;
                };
            } catch (RuntimeException ex) { throw invalidParamException(f.name+" 格式或选项无效"); }
            data.put(f.id,value);
        }
        return new ImportValues(data.isEmpty()?null:JsonUtils.toJsonString(data),
                selected.isEmpty()?null:JsonUtils.toJsonString(selected));
    }

    public static void validateReferences(String json,String values,
            AdminUserApi users,
            DeptApi departments) {
        if (values==null || json==null) return;
        var data=JsonUtils.parseObject(values,Map.class);
        Set<Long> userIds=new HashSet<>(), deptIds=new HashSet<>();
        for (Field f:schema(json,null).values()) {
            if (!(data.get(f.id) instanceof Number n)) continue;
            if (f.type.equals("user")) userIds.add(n.longValue());
            if (f.type.equals("dept")) deptIds.add(n.longValue());
        }
        if (!userIds.isEmpty()) users.validateUserList(userIds);
        if (!deptIds.isEmpty()) departments.validateDeptList(deptIds);
    }


    public static String visibleKeys(String schema, String keys) {
        if (keys == null || schema == null) return null;
        var allowed = schema(schema, null);
        return JsonUtils.toJsonString(JsonUtils.parseArray(keys, String.class).stream()
                .filter(key -> allowed.containsKey(key) && !allowed.get(key).managerOnly()).toList());
    }
}
