package cn.iocoder.yudao.module.infra.service.navigation;

import cn.iocoder.yudao.module.infra.service.navigation.ItNavigationService.*;
import jakarta.validation.Validator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
public class ItNavigationWorkbook {

    public static final int MAX_ROWS = 1000;

    public record ImportResult(int createdSystems, int createdEntries, int skippedSystems) {}
    private record CategoryKey(Long parentId, String name) {}
    private record SystemKey(long categoryId, String name) {}
    private record ImportSystem(int row, SystemSave system, List<Entry> entries) {}

    private final ItNavigationService service;
    private final JdbcTemplate jdbc;
    private final Validator validator;

    public ItNavigationWorkbook(ItNavigationService service, JdbcTemplate jdbc, Validator validator) {
        this.service = service;
        this.jdbc = jdbc;
        this.validator = validator;
    }

    public List<ItNavigationRow> exportRows() {
        Catalog catalog = service.catalog(true);
        Map<Long, Category> categories = new HashMap<>();
        catalog.categories().forEach(category -> categories.put(category.id(), category));
        List<ItNavigationRow> rows = new ArrayList<>();
        for (SystemItem system : catalog.systems()) {
            String path = categoryPath(categories, system.categoryId());
            for (Entry entry : system.entries()) {
                ItNavigationRow row = new ItNavigationRow();
                row.setCategory(path);
                row.setSystem(system.name());
                row.setAlias(system.alias());
                row.setSystemRemark(system.remark());
                row.setIcon(system.icon());
                row.setIconUrl(system.iconUrl());
                row.setUseLogo(flag(system.useLogo()));
                row.setColor(system.color());
                row.setSystemSort(system.sort());
                row.setSystemEnabled(flag(system.enabled()));
                row.setEntry(entry.name());
                row.setUrl(entry.url());
                row.setEnvironment(entry.environment());
                row.setEntryRemark(entry.remark());
                row.setEntrySort(entry.sort());
                row.setEntryEnabled(flag(entry.enabled()));
                row.setDefaultEntry(flag(entry.defaultEntry()));
                row.setShowOnHome(flag(entry.showOnHome()));
                row.setHomeSort(entry.homeSort());
                rows.add(row);
            }
        }
        return rows;
    }

    @Transactional
    public ImportResult importRows(List<ItNavigationRow> rows) {
        if (rows.isEmpty() || rows.size() > MAX_ROWS) {
            throw invalidParamException("请上传包含 1 至 {} 条入口的 Excel", MAX_ROWS);
        }
        // Resolve paths and names against one consistent catalog and serialize parallel imports.
        jdbc.execute("LOCK TABLE infra_it_nav_category IN SHARE ROW EXCLUSIVE MODE");
        jdbc.execute("LOCK TABLE infra_it_nav_system IN SHARE ROW EXCLUSIVE MODE");
        Catalog catalog = service.catalog(true);
        Map<CategoryKey, Long> categoryIds = new HashMap<>();
        catalog.categories().forEach(category ->
                categoryIds.put(new CategoryKey(category.parentId(), category.name()), category.id()));
        Set<SystemKey> existing = new HashSet<>();
        catalog.systems().forEach(system ->
                existing.add(new SystemKey(system.categoryId(), system.name().toLowerCase(Locale.ROOT))));
        Map<SystemKey, ImportSystem> groups = new LinkedHashMap<>();
        for (int index = 0; index < rows.size(); index++) {
            int rowNumber = index + 2;
            ItNavigationRow row = rows.get(index);
            long category = resolveCategory(categoryIds, row.getCategory(), rowNumber);
            String name = clean(row.getSystem());
            SystemKey key = new SystemKey(category, name.toLowerCase(Locale.ROOT));
            SystemSave draft = new SystemSave(null, category, name, clean(row.getAlias()), clean(row.getSystemRemark()),
                    clean(row.getIcon()), clean(row.getIconUrl()), readFlag(row.getUseLogo(), false, rowNumber),
                    clean(row.getColor()), sort(row.getSystemSort()),
                    readFlag(row.getSystemEnabled(), true, rowNumber), List.of());
            ImportSystem group = groups.computeIfAbsent(key,
                    ignored -> new ImportSystem(rowNumber, draft, new ArrayList<>()));
            if (!draft.equals(group.system())) {
                throw invalidParamException("第 {} 行与同一系统的首行配置不一致", rowNumber);
            }
            Entry entry = new Entry(null, clean(row.getEntry()), clean(row.getUrl()), clean(row.getEnvironment()),
                    clean(row.getEntryRemark()), row.getEntrySort() == null ? (group.entries().size() + 1) * 10 : row.getEntrySort(),
                    readFlag(row.getEntryEnabled(), true, rowNumber), readFlag(row.getDefaultEntry(), false, rowNumber),
                    readFlag(row.getShowOnHome(), false, rowNumber), sort(row.getHomeSort()));
            group.entries().add(entry);
        }

        int created = 0;
        int entries = 0;
        int skipped = 0;
        for (Map.Entry<SystemKey, ImportSystem> element : groups.entrySet()) {
            if (existing.contains(element.getKey())) {
                skipped++;
                continue;
            }
            ImportSystem group = element.getValue();
            SystemSave draft = group.system();
            SystemSave system = new SystemSave(null, draft.categoryId(), draft.name(), draft.alias(), draft.remark(),
                    draft.icon(), draft.iconUrl(), draft.useLogo(), draft.color(), draft.sort(), draft.enabled(), group.entries());
            var violations = validator.validate(system);
            if (!violations.isEmpty()) {
                var first = violations.iterator().next();
                throw invalidParamException("第 {} 行起，系统「{}」的数据无效：{} {}", group.row(), draft.name(),
                        first.getPropertyPath(), first.getMessage());
            }
            try {
                service.saveSystem(null, system);
            } catch (cn.iocoder.yudao.framework.common.exception.ServiceException exception) {
                throw invalidParamException("第 {} 行起，系统「{}」：{}", group.row(), draft.name(), exception.getMessage());
            }
            created++;
            entries += group.entries().size();
        }
        return new ImportResult(created, entries, skipped);
    }

    private long resolveCategory(Map<CategoryKey, Long> ids, String path, int row) {
        List<String> names = splitPath(clean(path));
        if (names.isEmpty() || names.size() > 20 || names.stream().anyMatch(name -> name.isEmpty() || name.length() > 100)) {
            throw invalidParamException("第 {} 行的分类路径无效，请用 / 分隔分类层级", row);
        }
        Long parent = null;
        for (String name : names) {
            CategoryKey key = new CategoryKey(parent, name);
            Long category = ids.get(key);
            if (category == null) {
                category = service.saveCategory(new CategorySave(null, parent, name, 0));
                ids.put(key, category);
            }
            parent = category;
        }
        return Objects.requireNonNull(parent);
    }

    private List<String> splitPath(String path) {
        List<String> names = new ArrayList<>();
        StringBuilder name = new StringBuilder();
        for (int index = 0; index < path.length(); index++) {
            char value = path.charAt(index);
            if (value == '\\' && index + 1 < path.length()
                    && (path.charAt(index + 1) == '/' || path.charAt(index + 1) == '\\')) {
                name.append(path.charAt(++index));
            } else if (value == '/') {
                names.add(name.toString().strip());
                name.setLength(0);
            } else {
                name.append(value);
            }
        }
        names.add(name.toString().strip());
        return names;
    }

    private String categoryPath(Map<Long, Category> categories, Long id) {
        Deque<String> names = new ArrayDeque<>();
        while (id != null) {
            Category category = categories.get(id);
            names.addFirst(category.name().replace("\\", "\\\\").replace("/", "\\/"));
            id = category.parentId();
        }
        return String.join(" / ", names);
    }

    private boolean readFlag(String value, boolean fallback, int row) {
        return switch (clean(value)) {
            case "" -> fallback;
            case "是" -> true;
            case "否" -> false;
            default -> throw invalidParamException("第 {} 行的开关值请填写「是」或「否」", row);
        };
    }

    private String flag(boolean value) {
        return value ? "是" : "否";
    }

    private String clean(String value) {
        return value == null ? "" : value.strip();
    }

    private int sort(Integer value) {
        return value == null ? 0 : value;
    }
}
