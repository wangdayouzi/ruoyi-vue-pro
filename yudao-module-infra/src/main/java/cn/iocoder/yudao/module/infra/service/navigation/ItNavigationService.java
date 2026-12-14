package cn.iocoder.yudao.module.infra.service.navigation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * IT 系统入口服务：目录全平台共享，不区分租户。
 *
 * 所有租户的登录用户读写同一份 infra_it_nav_* 数据，访问与维护仍由菜单权限控制。
 */
@Service
public class ItNavigationService {

    public record Category(long id, Long parentId, String name, int sort) {}
    public record CategorySave(Long id, Long parentId, @NotBlank @Size(max = 100) String name,
                               @NotNull @PositiveOrZero Integer sort) {}
    public record Entry(Long id, @NotBlank @Size(max = 100) String name,
                        @NotBlank @Size(max = 2048) String url,
                        @NotNull @Size(max = 40) String environment,
                        @Size(max = 500) String remark,
                        @NotNull @PositiveOrZero Integer sort, @NotNull Boolean enabled,
                        @NotNull Boolean defaultEntry, @NotNull Boolean showOnHome,
                        @NotNull @PositiveOrZero Integer homeSort) {}
    public record SystemSave(@PositiveOrZero Integer version, @NotNull Long categoryId,
                             @NotBlank @Size(max = 100) String name, @NotNull @Size(max = 100) String alias,
                             @Size(max = 500) String remark,
                             @NotNull @Pattern(regexp = "[a-z0-9:-]*") @Size(max = 80) String icon,
                             @Size(max = 2048) String iconUrl, Boolean useLogo,
                             @NotNull @Pattern(regexp = "(#[0-9a-fA-F]{6})?") String color,
                             @NotNull @PositiveOrZero Integer sort, @NotNull Boolean enabled,
                             @NotEmpty @Size(max = 100) List<@NotNull @Valid Entry> entries) {}
    public record SystemItem(long id, int version, long categoryId, String name, String alias,
                             String remark, String icon, String iconUrl, boolean useLogo, String color, int sort,
                             boolean enabled, List<Entry> entries) {}
    public record SystemMove(@NotNull @PositiveOrZero Integer version, @NotNull Long categoryId,
                             Long anchorId, boolean before) {}
    public record SystemOrderItem(@NotNull Long id, @NotNull @PositiveOrZero Integer version) {}
    public record SystemOrder(@NotEmpty List<@NotNull @Valid SystemOrderItem> systems) {}
    public record Catalog(List<Category> categories, List<SystemItem> systems) {}
    public record HomeLink(long id, String name, String url, String icon, String iconUrl, String color) {}

    private final JdbcTemplate jdbc;

    public ItNavigationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final RowMapper<Entry> ENTRY_MAPPER = (rs, row) -> new Entry(
            rs.getLong("id"), rs.getString("name"), rs.getString("url"), rs.getString("environment"),
            rs.getString("visible_remark"), rs.getInt("sort"), rs.getBoolean("enabled"),
            rs.getBoolean("default_entry"), rs.getBoolean("show_on_home"), rs.getInt("home_sort"));

    private List<Category> categories() {
        return jdbc.query("""
                SELECT id, parent_id, name, sort FROM infra_it_nav_category
                ORDER BY sort, id
                """, (rs, row) -> new Category(rs.getLong("id"), rs.getObject("parent_id", Long.class),
                rs.getString("name"), rs.getInt("sort")));
    }

    public List<HomeLink> home() {
        return jdbc.query("""
                SELECT e.id, CASE WHEN e.name = s.name THEN s.name ELSE s.name || ' · ' || e.name END AS name,
                       e.url, s.icon,
                       CASE WHEN COALESCE(s.use_logo, s.icon_url <> '') THEN s.icon_url ELSE '' END AS icon_url,
                       s.color
                FROM infra_it_nav_entry e
                JOIN infra_it_nav_system s ON s.id = e.system_id
                WHERE e.enabled AND e.show_on_home AND s.enabled AND NOT s.deleted
                ORDER BY e.home_sort, s.sort, e.sort, e.id
                """, (rs, row) -> new HomeLink(rs.getLong("id"), rs.getString("name"), rs.getString("url"),
                rs.getString("icon"), rs.getString("icon_url"), rs.getString("color")));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Catalog catalog(boolean management) {
        Map<Long, List<Entry>> entriesBySystem = new HashMap<>();
        jdbc.query("""
                SELECT *, CASE WHEN ? THEN remark END AS visible_remark
                FROM infra_it_nav_entry WHERE (? OR enabled) ORDER BY sort, id
                """, rs -> {
            entriesBySystem.computeIfAbsent(rs.getLong("system_id"), id -> new ArrayList<>())
                    .add(ENTRY_MAPPER.mapRow(rs, 0));
        }, management, management);
        List<SystemItem> systems = jdbc.query("""
                SELECT *, COALESCE(use_logo, icon_url <> '') AS effective_use_logo FROM infra_it_nav_system
                WHERE NOT deleted AND (? OR enabled) ORDER BY sort, id
                """, (rs, row) -> new SystemItem(rs.getLong("id"), rs.getInt("version"),
                rs.getLong("category_id"), rs.getString("name"), rs.getString("alias"),
                management ? rs.getString("remark") : null,
                rs.getString("icon"), rs.getString("icon_url"), rs.getBoolean("effective_use_logo"),
                rs.getString("color"), rs.getInt("sort"), rs.getBoolean("enabled"),
                entriesBySystem.getOrDefault(rs.getLong("id"), List.of())), management);
        if (!management) {
            systems = systems.stream().filter(item -> !item.entries().isEmpty()).toList();
        }
        return new Catalog(categories(), systems);
    }

    @Transactional
    public long saveCategory(CategorySave request) {
        // Serialize category edits so concurrent moves cannot create a cycle.
        jdbc.execute("LOCK TABLE infra_it_nav_category IN SHARE ROW EXCLUSIVE MODE");
        List<Category> categories = categories();
        Map<Long, Category> byId = new HashMap<>();
        categories.forEach(category -> byId.put(category.id(), category));
        if (request.id() != null && !byId.containsKey(request.id())) {
            throw invalidParamException("分类不存在");
        }
        Long parentId = request.parentId();
        Set<Long> ancestors = new HashSet<>();
        for (Long parent = parentId; parent != null; parent = byId.get(parent).parentId()) {
            if (!byId.containsKey(parent) || parent.equals(request.id()) || !ancestors.add(parent)) {
                throw invalidParamException("上级分类无效");
            }
        }
        String name = request.name().strip();
        for (Category category : categories) {
            if (!Objects.equals(category.id(), request.id())
                    && Objects.equals(category.parentId(), parentId) && category.name().equals(name)) {
                throw invalidParamException("同级分类已存在相同名称");
            }
        }
        String operator = Objects.toString(getLoginUserId(), "");
        if (request.id() == null) {
            return jdbc.queryForObject("""
                    INSERT INTO infra_it_nav_category (parent_id, name, sort, updater)
                    VALUES (?, ?, ?, ?) RETURNING id
                    """, Long.class, parentId, name, request.sort(), operator);
        }
        jdbc.update("""
                UPDATE infra_it_nav_category SET parent_id = ?, name = ?, sort = ?, updater = ?, update_time = now()
                WHERE id = ?
                """, parentId, name, request.sort(), operator, request.id());
        return request.id();
    }

    @Transactional
    public void reorderCategory(long id, long anchorId, boolean before) {
        jdbc.execute("LOCK TABLE infra_it_nav_category IN SHARE ROW EXCLUSIVE MODE");
        List<Category> categories = categories();
        Category current = categories.stream().filter(category -> category.id() == id).findFirst()
                .orElseThrow(() -> invalidParamException("分类不存在"));
        List<Long> ordered = new ArrayList<>(categories.stream()
                .filter(category -> Objects.equals(category.parentId(), current.parentId()) && category.id() != id)
                .map(Category::id).toList());
        int index = ordered.indexOf(anchorId);
        if (index < 0) {
            throw invalidParamException("目标位置必须是同级分类");
        }
        ordered.add(index + (before ? 0 : 1), id);
        String operator = Objects.toString(getLoginUserId(), "");
        for (int position = 0; position < ordered.size(); position++) {
            int sort = (position + 1) * 10;
            jdbc.update("""
                    UPDATE infra_it_nav_category SET sort = ?, updater = ?, update_time = now()
                    WHERE id = ? AND sort <> ?
                    """, sort, operator, ordered.get(position), sort);
        }
    }

    @Transactional
    public long saveSystem(Long id, SystemSave request) {
        if (categories().stream().noneMatch(category -> category.id() == request.categoryId())) {
            throw invalidParamException("请选择有效分类");
        }
        validateEntries(request.entries());
        String remark = request.remark() == null ? null : request.remark().strip();
        String iconUrl = validateIconUrl(request.iconUrl());
        Boolean useLogo = request.useLogo();
        if (Boolean.TRUE.equals(useLogo) && ((id == null && iconUrl == null) || "".equals(iconUrl))) {
            throw invalidParamException("请先获取或上传 Logo");
        }
        String operator = Objects.toString(getLoginUserId(), "");
        if (id == null) {
            id = jdbc.queryForObject("""
                    INSERT INTO infra_it_nav_system (category_id, name, alias, remark, icon, icon_url, use_logo, color, sort, enabled, updater)
                    VALUES (?, ?, ?, COALESCE(?, ''), ?, COALESCE(?, ''), ?, ?, ?, ?, ?) RETURNING id
                    """, Long.class, request.categoryId(), request.name().strip(), request.alias().strip(),
                    remark, request.icon(), iconUrl, useLogo, request.color(), request.sort(), request.enabled(), operator);
        } else {
            int changed = jdbc.update("""
                    UPDATE infra_it_nav_system SET category_id = ?, name = ?, alias = ?, remark = COALESCE(?, remark), icon = ?,
                      icon_url = COALESCE(?, icon_url), use_logo = COALESCE(?, use_logo), color = ?,
                      sort = ?, enabled = ?, version = version + 1, updater = ?, update_time = now()
                    WHERE id = ? AND version = ? AND NOT deleted
                    """, request.categoryId(), request.name().strip(), request.alias().strip(), remark, request.icon(), iconUrl,
                    useLogo, request.color(), request.sort(), request.enabled(), operator, id, request.version());
            if (changed == 0) {
                throw invalidParamException("系统不存在或已修改，请重新加载后编辑");
            }
        }
        saveEntries(id, request.entries(), operator);
        return id;
    }

    @Transactional
    public void moveSystem(long id, SystemMove request) {
        jdbc.execute("LOCK TABLE infra_it_nav_system IN SHARE ROW EXCLUSIVE MODE");
        if (categories().stream().noneMatch(category -> category.id() == request.categoryId())) {
            throw invalidParamException("目标分类不存在");
        }
        List<Integer> versions = jdbc.queryForList(
                "SELECT version FROM infra_it_nav_system WHERE id = ? AND NOT deleted", Integer.class, id);
        if (versions.isEmpty() || !versions.get(0).equals(request.version())) {
            throw invalidParamException("系统已修改，请刷新后重试");
        }
        List<Long> ordered = jdbc.queryForList("""
                SELECT id FROM infra_it_nav_system WHERE category_id = ? AND NOT deleted AND id <> ?
                ORDER BY sort, id
                """, Long.class, request.categoryId(), id);
        Long anchor = request.anchorId();
        int index = anchor == null ? ordered.size() : ordered.indexOf(anchor);
        if (index < 0) {
            throw invalidParamException("排序位置已变化，请刷新后重试");
        }
        ordered.add(index + (anchor != null && !request.before() ? 1 : 0), id);
        writeSystemOrder(request.categoryId(), ordered);
    }

    @Transactional
    public void reorderSystems(long categoryId, SystemOrder request) {
        jdbc.execute("LOCK TABLE infra_it_nav_system IN SHARE ROW EXCLUSIVE MODE");
        Map<Long, Integer> existing = new HashMap<>();
        jdbc.query("""
                SELECT id, version FROM infra_it_nav_system WHERE category_id = ? AND NOT deleted
                """, rs -> {
            existing.put(rs.getLong("id"), rs.getInt("version"));
        }, categoryId);
        List<Long> ordered = new ArrayList<>(request.systems().size());
        for (SystemOrderItem item : request.systems()) {
            if (!Objects.equals(existing.remove(item.id()), item.version())) {
                throw invalidParamException("分类中的系统已变化，请刷新后重新调整顺序");
            }
            ordered.add(item.id());
        }
        if (!existing.isEmpty()) {
            throw invalidParamException("分类中的系统已变化，请刷新后重新调整顺序");
        }
        writeSystemOrder(categoryId, ordered);
    }

    private void writeSystemOrder(long categoryId, List<Long> ordered) {
        String operator = Objects.toString(getLoginUserId(), "");
        for (int position = 0; position < ordered.size(); position++) {
            int sort = (position + 1) * 10;
            jdbc.update("""
                    UPDATE infra_it_nav_system SET category_id = ?, sort = ?, version = version + 1,
                        updater = ?, update_time = now()
                    WHERE id = ? AND (category_id IS DISTINCT FROM ? OR sort IS DISTINCT FROM ?)
                    """, categoryId, sort, operator, ordered.get(position), categoryId, sort);
        }
    }

    public void deleteSystem(long id, int version) {
        int changed = jdbc.update("""
                UPDATE infra_it_nav_system SET deleted = true, version = version + 1, updater = ?, update_time = now()
                WHERE id = ? AND version = ? AND NOT deleted
                """, Objects.toString(getLoginUserId(), ""), id, version);
        if (changed == 0) {
            throw invalidParamException("系统不存在或已修改，请刷新后重试");
        }
    }

    private void saveEntries(long system, List<Entry> entries, String operator) {
        Set<Long> existing = new HashSet<>(jdbc.queryForList("""
                SELECT id FROM infra_it_nav_entry WHERE system_id = ?
                """, Long.class, system));
        for (Entry entry : entries) {
            String remark = entry.remark() == null ? null : entry.remark().strip();
            if (entry.id() == null) {
                jdbc.update("""
                        INSERT INTO infra_it_nav_entry
                            (name, url, environment, remark, sort, enabled, default_entry,
                             show_on_home, home_sort, updater, system_id)
                        VALUES (?, ?, ?, COALESCE(?, ''), ?, ?, ?, ?, ?, ?, ?)
                        """, entry.name().strip(), entry.url().strip(), entry.environment().strip(),
                        remark, entry.sort(), entry.enabled(), entry.defaultEntry(),
                        entry.showOnHome(), entry.homeSort(), operator, system);
            } else {
                if (!existing.remove(entry.id())) {
                    throw invalidParamException("入口不存在或重复提交");
                }
                jdbc.update("""
                        UPDATE infra_it_nav_entry SET name = ?, url = ?, environment = ?,
                            remark = COALESCE(?, remark), sort = ?, enabled = ?, default_entry = ?, show_on_home = ?, home_sort = ?,
                            updater = ?, update_time = now()
                        WHERE system_id = ? AND id = ?
                        """, entry.name().strip(), entry.url().strip(), entry.environment().strip(),
                        remark, entry.sort(), entry.enabled(), entry.defaultEntry(),
                        entry.showOnHome(), entry.homeSort(), operator, system, entry.id());
            }
        }
        if (!existing.isEmpty()) {
            throw invalidParamException("已有入口请通过停用操作下线");
        }
    }

    private String validateIconUrl(String value) {
        if (value == null || value.isBlank()) {
            return value == null ? null : "";
        }
        String address = value.strip();
        try {
            URI uri = URI.create(address);
            if (address.startsWith("/") && !address.startsWith("//") && uri.getRawAuthority() == null) {
                return address;
            }
            if (("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getPort() != 0 && uri.getPort() <= 65535) {
                return address;
            }
        } catch (IllegalArgumentException ignored) {
            // Report an input error for malformed URLs.
        }
        throw invalidParamException("图标地址无效");
    }

    private void validateEntries(List<Entry> entries) {
        Set<String> names = new HashSet<>();
        Set<String> urls = new HashSet<>();
        if (entries.stream().filter(Entry::defaultEntry).count() > 1) {
            throw invalidParamException("同一个系统最多可指定一个默认入口");
        }
        for (Entry entry : entries) {
            if (!names.add(entry.name().strip().toLowerCase(Locale.ROOT))) {
                throw invalidParamException("同一个系统下存在重复的入口名称");
            }
            try {
                URI url = URI.create(entry.url().strip());
                String scheme = url.getScheme();
                if ((!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                        || url.getHost() == null || url.getUserInfo() != null
                        || url.getPort() == 0 || url.getPort() > 65535) {
                    throw new IllegalArgumentException();
                }
                if (!urls.add(url.normalize().toString())) {
                    throw invalidParamException("同一个系统下存在重复的入口地址");
                }
            } catch (IllegalArgumentException ex) {
                throw invalidParamException("入口地址须为有效的 HTTP 或 HTTPS 地址，且不能包含账号或密码");
            }
        }
    }
}
