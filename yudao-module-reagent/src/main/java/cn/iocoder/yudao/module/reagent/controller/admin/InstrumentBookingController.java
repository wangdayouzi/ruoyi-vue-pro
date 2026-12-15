package cn.iocoder.yudao.module.reagent.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.reagent.dal.mysql.ReagentItemMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.ReagentClinicalMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception0;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.getRequiredTenantId;

@RestController
@RequestMapping("/reagent/instrument-booking")
@RequiredArgsConstructor
public class InstrumentBookingController {
    private final JdbcTemplate jdbc;
    private final ReagentItemMapper items;
    private final ReagentClinicalMapper clinicals;

    public record Instrument(Long id, @NotBlank @Size(max = 60) String code,
                             @NotBlank @Size(max = 120) String name,
                             @NotBlank @Size(max = 60) String category,
                             @NotBlank @Size(max = 60) String site,
                             @Size(max = 160) String location, @Size(max = 120) String model,
                             @NotNull Long ownerId, @NotNull Boolean enabled) {}

    public record Booking(Long id, Integer version, Long instrumentId, Long itemId, Long clinicalId,
                          @NotBlank @Size(max = 60) String purpose, Long sdId,
                          List<@NotNull Long> operatorIds, LocalDateTime startsAt, LocalDateTime endsAt,
                          @NotBlank @Size(max = 60) String category, Integer minutes,
                          LocalDateTime deadline, @Size(max = 500) String notes) {}

    @GetMapping("/instruments")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:query')")
    public CommonResult<List<Map<String, Object>>> instruments() {
        return success(jdbc.queryForList("""
                SELECT * FROM reagent_instrument WHERE tenant_id=? ORDER BY site, code
                """, getRequiredTenantId()));
    }

    @PostMapping("/instrument")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:maintain')")
    public CommonResult<Long> saveInstrument(@Valid @RequestBody Instrument req) {
        long tenant = getRequiredTenantId();
        requireDictionary("reagent_instrument_category", req.category());
        requireUser(tenant, req.ownerId());
        try {
            if (req.id() == null) {
                return success(jdbc.queryForObject("""
                        INSERT INTO reagent_instrument
                        (tenant_id,code,name,category,site,location,model,owner_id,enabled)
                        VALUES (?,?,?,?,?,?,?,?,?) RETURNING id
                        """, Long.class, tenant, req.code().trim(), req.name(), req.category(), req.site(),
                        req.location(), req.model(), req.ownerId(), req.enabled()));
            }
            require(jdbc.update("""
                    UPDATE reagent_instrument SET code=?,name=?,category=?,site=?,location=?,model=?,owner_id=?,enabled=?
                    WHERE tenant_id=? AND id=?
                    """, req.code().trim(), req.name(), req.category(), req.site(), req.location(), req.model(),
                    req.ownerId(), req.enabled(), tenant, req.id()) == 1, "仪器不存在");
            return success(req.id());
        } catch (DuplicateKeyException ex) {
            throw exception0(1_090_020_001, "仪器编号已存在");
        }
    }

    @GetMapping("/schedule")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:query')")
    public CommonResult<List<Map<String, Object>>> schedule(
            @RequestParam String from, @RequestParam String to) {
        LocalDateTime start = LocalDateTime.parse(from);
        LocalDateTime end = LocalDateTime.parse(to);
        require(end.isAfter(start) && !end.isAfter(start.plusDays(93)), "查询时间范围应在93天以内");
        var rows = jdbc.queryForList("""
                SELECT b.*, COALESCE((
                  SELECT string_agg(u.nickname, '、' ORDER BY u.id) FROM system_users u
                  WHERE u.tenant_id=b.tenant_id AND u.id::text=ANY(string_to_array(b.operator_ids, ','))
                ), '') AS operator_names
                FROM reagent_instrument_booking b
                WHERE b.tenant_id=? AND (b.starts_at IS NULL OR (b.starts_at<? AND b.ends_at>?))
                ORDER BY b.starts_at NULLS FIRST, b.id
                """, getRequiredTenantId(), end, start);
        rows.forEach(row -> List.of("starts_at", "ends_at", "released_at", "deadline", "created_at")
                .forEach(key -> {
                    if (row.get(key) instanceof java.sql.Timestamp timestamp) {
                        row.put(key, timestamp.toLocalDateTime().format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME));
                    }
                }));
        return success(rows);
    }

    @PostMapping("/booking")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:write')")
    @Transactional
    public CommonResult<Long> save(@Valid @RequestBody Booking req) {
        long tenant = getRequiredTenantId();
        long user = getLoginUserId();
        require(!"maintenance".equals(req.purpose()), "请从仪器管理登记停机");
        requireDictionary("reagent_instrument_purpose", req.purpose());
        Map<String, Object> existing = req.id() == null ? null : lockBooking(tenant, req.id());
        if (existing != null) {
            requireEditable(existing);
            require(java.util.Objects.equals(req.version(), existing.get("version")), "预约已被更新，请刷新后重试");
            require((existing.get("starts_at") == null || now().isBefore(time(existing, "starts_at"))
                    || (java.util.Objects.equals(req.instrumentId(), existing.get("instrument_id"))
                        && java.util.Objects.equals(req.startsAt(), time(existing, "starts_at")))), "进行中的预约只能延长或提前释放");
        }
        List<Long> operators = req.operatorIds() == null ? List.of() : req.operatorIds().stream().distinct().toList();
        require(operators.size() <= 30, "最多选择30名实验员");
        operators.forEach(id -> requireUser(tenant, id));
        if (req.sdId() != null) {
            requireUser(tenant, req.sdId());
        }
        var item = req.itemId() == null ? null : items.selectById(req.itemId());
        require(req.itemId() == null || (item != null && Integer.valueOf(0).equals(item.getStatus())), "项目号不可用");
        require(!"project".equals(req.purpose()) || item != null, "请选择项目号");
        var clinical = item == null || item.getClinicalId() == null ? null : clinicals.selectById(item.getClinicalId());
        require(req.clinicalId() == null || (clinical != null && req.clinicalId().equals(clinical.getId())),
                "临床方案与项目号不匹配");
        Long clinicalId = clinical == null ? null : clinical.getId();
        String clinicalNumber = clinical == null ? null : clinical.getNumber();
        String project = item == null ? null : item.getBaseId();
        String category = req.category();
        if (req.instrumentId() != null) {
            require(!operators.isEmpty(), "请选择实验员");
            var instrument = lockInstrument(tenant, req.instrumentId());
            require(Boolean.TRUE.equals(instrument.get("enabled")), "仪器已停用");
            checkWindow(req.startsAt(), req.endsAt());
            require(req.endsAt().isAfter(now()), "结束时间不能早于当前时间");
            require(existing != null && existing.get("starts_at") != null
                    && java.util.Objects.equals(req.startsAt(), time(existing, "starts_at")) || !req.startsAt().isBefore(now().withSecond(0).withNano(0)),
                    "开始时间不能早于当前时间");
            checkConflict(tenant, req.instrumentId(), req.id(), req.startsAt(), req.endsAt());
            category = (String) instrument.get("category");
        } else {
            requireDictionary("reagent_instrument_category", category);
            require(req.startsAt() == null && req.endsAt() == null && req.minutes() != null
                    && req.minutes() > 0 && req.deadline() != null, "待排预约须填写预计时长及最晚完成时间");
        }
        String operatorIds = String.join(",", operators.stream().map(String::valueOf).toList());
        if (existing == null) {
            return success(jdbc.queryForObject("""
                    INSERT INTO reagent_instrument_booking
                    (tenant_id,instrument_id,item_id,clinical_id,project_no,clinical_number,purpose,sd_id,
                    operator_ids,starts_at,ends_at,category,minutes,deadline,notes,creator_id)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id
                    """, Long.class, tenant, req.instrumentId(), req.itemId(), clinicalId, project, clinicalNumber,
                    req.purpose(), req.sdId(), operatorIds, req.startsAt(), req.endsAt(), category,
                    req.minutes(), req.deadline(), req.notes(), user));
        }
        jdbc.update("""
                UPDATE reagent_instrument_booking SET instrument_id=?,item_id=?,clinical_id=?,project_no=?,
                clinical_number=?,purpose=?,sd_id=?,operator_ids=?,starts_at=?,ends_at=?,category=?,minutes=?,
                deadline=?,notes=?,version=version+1 WHERE tenant_id=? AND id=?
                """, req.instrumentId(), req.itemId(), clinicalId, project, clinicalNumber, req.purpose(), req.sdId(),
                operatorIds, req.startsAt(), req.endsAt(), category, req.minutes(), req.deadline(), req.notes(),
                tenant, req.id());
        return success(req.id());
    }

    @PostMapping("/booking/{id}/{action}")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:write')")
    @Transactional
    public CommonResult<Boolean> change(@PathVariable Long id, @PathVariable String action) {
        long tenant = getRequiredTenantId();
        var row = lockBooking(tenant, id);
        requireEditable(row);
        if ("release".equals(action)) {
            require(row.get("starts_at") != null && !now().isBefore(time(row, "starts_at")), "预约尚未开始");
            lockInstrument(tenant, (Long) row.get("instrument_id"));
            jdbc.update("UPDATE reagent_instrument_booking SET released_at=?, version=version+1 WHERE tenant_id=? AND id=?",
                    now(), tenant, id);
        } else if ("cancel".equals(action)) {
            require(row.get("starts_at") == null || now().isBefore(time(row, "starts_at")), "进行中的预约可提前释放");
            if (row.get("instrument_id") != null) {
                lockInstrument(tenant, (Long) row.get("instrument_id"));
            }
            jdbc.update("UPDATE reagent_instrument_booking SET cancelled=true, version=version+1 WHERE tenant_id=? AND id=?", tenant, id);
        } else {
            throw exception0(1_090_020_001, "不支持的操作");
        }
        return success(true);
    }

    public record Downtime(@NotNull Long instrumentId, @NotNull LocalDateTime startsAt,
                           @NotNull LocalDateTime endsAt, @NotBlank @Size(max = 500) String notes) {}

    @PostMapping("/downtime")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:maintain')")
    @Transactional
    public CommonResult<Long> downtime(@Valid @RequestBody Downtime req) {
        long tenant = getRequiredTenantId();
        var instrument = lockInstrument(tenant, req.instrumentId());
        checkWindow(req.startsAt(), req.endsAt());
        require(req.endsAt().isAfter(now()), "停机时间已结束");
        checkConflict(tenant, req.instrumentId(), null, req.startsAt(), req.endsAt());
        return success(jdbc.queryForObject("""
                INSERT INTO reagent_instrument_booking
                (tenant_id,instrument_id,purpose,starts_at,ends_at,category,notes,creator_id)
                VALUES (?,?,'maintenance',?,?,?,?,?) RETURNING id
                """, Long.class, tenant, req.instrumentId(), req.startsAt(), req.endsAt(),
                instrument.get("category"), req.notes(), getLoginUserId()));
    }

    @DeleteMapping("/downtime/{id}")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:maintain')")
    @Transactional
    public CommonResult<Boolean> cancelDowntime(@PathVariable Long id) {
        long tenant = getRequiredTenantId();
        var rows = jdbc.queryForList("""
                SELECT * FROM reagent_instrument_booking WHERE tenant_id=? AND id=? AND purpose='maintenance' FOR UPDATE
                """, tenant, id);
        require(!rows.isEmpty(), "停机记录不存在");
        requireEditable(rows.get(0));
        lockInstrument(tenant, (Long) rows.get(0).get("instrument_id"));
        if (now().isBefore(time(rows.get(0), "starts_at"))) {
            jdbc.update("UPDATE reagent_instrument_booking SET cancelled=true, version=version+1 WHERE tenant_id=? AND id=?", tenant, id);
        } else {
            jdbc.update("UPDATE reagent_instrument_booking SET released_at=?, version=version+1 WHERE tenant_id=? AND id=?", now(), tenant, id);
        }
        return success(true);
    }

    private Map<String, Object> lockBooking(long tenant, long id) {
        var rows = jdbc.queryForList("SELECT * FROM reagent_instrument_booking WHERE tenant_id=? AND id=? FOR UPDATE",
                tenant, id);
        require(!rows.isEmpty(), "预约不存在");
        var row = rows.get(0);
        require(!"maintenance".equals(row.get("purpose")), "请从仪器管理调整停机");
        Long user = getLoginUserId();
        require(user.equals(row.get("creator_id")) || user.equals(row.get("sd_id"))
                || List.of(((String) row.get("operator_ids")).split(",")).contains(user.toString()),
                "仅预约人、SD或实验员可调整该预约");
        return row;
    }

    private Map<String, Object> lockInstrument(long tenant, long id) {
        var rows = jdbc.queryForList("SELECT * FROM reagent_instrument WHERE tenant_id=? AND id=? FOR UPDATE",
                tenant, id);
        require(!rows.isEmpty(), "仪器不存在");
        return rows.get(0);
    }

    private void checkConflict(long tenant, long instrument, Long id, LocalDateTime start, LocalDateTime end) {
        require(!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM reagent_instrument_booking
                WHERE tenant_id=? AND instrument_id=? AND id<>? AND NOT cancelled
                 AND starts_at<? AND COALESCE(released_at,ends_at)>?)
                """, Boolean.class, tenant, instrument, id == null ? 0L : id, end, start)), "仪器在该时段已被占用");
    }

    private void requireDictionary(String type, String value) {
        require(Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM system_dict_data WHERE dict_type=? AND value=? AND deleted=0 AND status=0)
                """, Boolean.class, type, value)), "所选字典项不可用");
    }
    private void requireUser(long tenant, long user) {
        require(Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM system_users WHERE tenant_id=? AND id=? AND deleted=0 AND status=0)
                """, Boolean.class, tenant, user)), "选择的人员不可用");
    }

    private static void requireEditable(Map<String, Object> row) {
        require(!Boolean.TRUE.equals(row.get("cancelled")) && row.get("released_at") == null
                && (row.get("ends_at") == null || now().isBefore(time(row, "ends_at"))), "该预约已经结束");
    }

    private static void checkWindow(LocalDateTime start, LocalDateTime end) {
        require(start != null && end != null && end.isAfter(start)
                && start.getSecond() == 0 && start.getNano() == 0 && end.getSecond() == 0 && end.getNano() == 0,
                "请输入有效的分钟级预约起止时间");
    }

    private static LocalDateTime time(Map<String, Object> row, String key) {
        return ((java.sql.Timestamp) row.get(key)).toLocalDateTime();
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw exception0(1_090_020_001, message);
        }
    }
}
