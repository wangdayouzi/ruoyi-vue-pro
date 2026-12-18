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

import java.time.LocalDate;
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

    public record Booking(Long id, Integer version, @NotNull Long instrumentId, Long itemId, Long clinicalId,
                          @NotBlank @Size(max = 60) String purpose,
                          List<@NotNull Long> operatorIds, LocalDateTime startsAt, LocalDateTime endsAt,
                          @NotBlank @Size(max = 60) String category, @Size(max = 500) String notes) {}

    public record Instrument(Long id, @NotBlank @Size(max=60) String code,
            @NotBlank @Size(max=120) String name, @NotBlank String category,
            @Size(max=160) String location, @Size(max=120) String model, Long ownerId,
            Long secondaryId, String englishName, String manufacturer, String serialNo,
            String grade, String notes, String attachment, LocalDate commissioned, LocalDate supplierStart, LocalDate supplierEnd,
            @NotNull Boolean bookable, @NotBlank String state) {}

    @GetMapping("/instruments")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:query')")
    public CommonResult<List<Map<String, Object>>> instruments(@RequestParam(defaultValue="false") boolean inventory,
                                                         @RequestParam(defaultValue="false") boolean history) {
        return success(jdbc.queryForList("""
                SELECT i.*,i.commissioned::text AS commissioned_date,
                  i.supplier_warranty_start::text AS supplier_start,i.supplier_warranty_end::text AS supplier_end,
                  (SELECT min(p.due)::text FROM reagent_instrument_plan p
                   WHERE p.tenant_id=i.tenant_id AND p.instrument_id=i.id AND active AND blocking) AS limit_date,
                  (SELECT count(*) FROM reagent_instrument_booking b WHERE b.tenant_id=i.tenant_id
                   AND b.instrument_id=i.id AND NOT cancelled AND purpose<>'maintenance'
                   AND coalesce(released_at,ends_at)>localtimestamp) AS upcoming
                FROM reagent_instrument i WHERE tenant_id=?
                   AND ((state<>'已删除' AND (? OR bookable)) OR (? AND state='已删除'))
                ORDER BY (state='退役'),bookable DESC,code
                """, getRequiredTenantId(), inventory, history));
    }

    @PostMapping("/instrument")
    @Transactional
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:maintain')")
    public CommonResult<Long> saveInstrument(@Valid @RequestBody Instrument req) {
        long tenant = getRequiredTenantId();
        requireDictionary("reagent_instrument_category", req.category());
        require(List.of("在用","停用","维修","待放行","转移","退役").contains(req.state()),"设备状态不正确");
        require(req.supplierStart()==null || req.supplierEnd()==null || !req.supplierEnd().isBefore(req.supplierStart()),
                "维保到期日期不能早于开始日期");
        if (req.ownerId()!=null) requireUser(tenant,req.ownerId());
        if (req.secondaryId()!=null) requireUser(tenant,req.secondaryId());
        try {
            Long id=req.id();
            String before="未建档";
            if (id==null) {
                id=jdbc.queryForObject("""
                        INSERT INTO reagent_instrument(tenant_id,code,name,category,site)
                        VALUES(?,?,?,?,'') RETURNING id
                        """,Long.class,tenant,req.code().trim(),req.name(),req.category());
            } else {
                var old=lockInstrument(tenant,id);
                before=old.get("state").toString();
                if ("在用".equals(req.state()) && !"在用".equals(before)) {
                    requireReady(tenant,id);
                }
                if (Boolean.TRUE.equals(old.get("bookable")) && !req.bookable()) {
                    require(!Boolean.TRUE.equals(jdbc.queryForObject("""
                            SELECT EXISTS(SELECT 1 FROM reagent_instrument_booking WHERE tenant_id=? AND instrument_id=?
                            AND NOT cancelled AND purpose<>'maintenance' AND coalesce(released_at,ends_at)>localtimestamp)
                            """,Boolean.class,tenant,id)), "请先调整或取消未结束的预约，再移出预约看板");
                }
            }
            jdbc.update("""
                UPDATE reagent_instrument SET code=?,name=?,category=?,location=?,model=?,owner_id=?,enabled=?,
                secondary_id=?,english_name=?,manufacturer=?,serial_no=?,grade=?,notes=?,attachment=?,
                commissioned=?,supplier_warranty_start=?,supplier_warranty_end=?,bookable=?,state=? WHERE tenant_id=? AND id=?
                """,req.code().trim(),req.name(),req.category(),req.location(),req.model(),req.ownerId(),
                "在用".equals(req.state()),req.secondaryId(),req.englishName(),req.manufacturer(),req.serialNo(),
                req.grade(),req.notes(),req.attachment(),req.commissioned(),req.supplierStart(),req.supplierEnd(),req.bookable(),req.state(),tenant,id);
            if (!before.equals(req.state())) stateEvent(tenant,id,before,req.state());
            return success(id);
        } catch (DuplicateKeyException ex) {
            throw exception0(1_090_020_001, "仪器编号已存在");
        }
    }

    @DeleteMapping("/instrument/{id}")
    @Transactional
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:maintain')")
    public CommonResult<Boolean> deleteInstrument(@PathVariable long id) {
        long tenant = getRequiredTenantId();
        var device = lockInstrument(tenant, id);
        require(!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM reagent_instrument_booking
                    WHERE tenant_id=? AND instrument_id=? AND NOT cancelled
                      AND coalesce(released_at,ends_at)>?)
                """, Boolean.class, tenant, id, now())), "存在未开始或进行中的预约或暂停时段，请先处理后再删除");
        jdbc.update("DELETE FROM reagent_instrument_plan WHERE tenant_id=? AND instrument_id=?", tenant, id);
        boolean hasHistory = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM reagent_instrument_booking WHERE tenant_id=? AND instrument_id=?)
                    OR EXISTS (SELECT 1 FROM reagent_instrument_event WHERE tenant_id=? AND instrument_id=?)
                """, Boolean.class, tenant, id, tenant, id));
        if (hasHistory) {
            // Keep the original key for historical bookings, results and reports.
            jdbc.update("UPDATE reagent_instrument SET state='已删除',bookable=false,enabled=false WHERE tenant_id=? AND id=?",
                    tenant, id);
            stateEvent(tenant,id,(String) device.get("state"),"已删除");
        } else {
            jdbc.update("DELETE FROM reagent_instrument WHERE tenant_id=? AND id=?", tenant, id);
        }
        return success(true);
    }

    @DeleteMapping("/plan/{id}")
    @Transactional
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:maintain')")
    public CommonResult<Boolean> deletePlan(@PathVariable long id, @RequestParam long instrumentId,
                                             @RequestParam int version) {
        long tenant = getRequiredTenantId();
        lockInstrument(tenant, instrumentId);
        int removed = jdbc.update("""
                DELETE FROM reagent_instrument_plan p
                WHERE p.tenant_id=? AND p.instrument_id=? AND p.id=? AND p.version=? AND p.last_done IS NULL
                  AND NOT EXISTS (SELECT 1 FROM reagent_instrument_event e
                      WHERE e.tenant_id=p.tenant_id AND e.instrument_id=p.instrument_id AND e.task=p.task)
                """, tenant, instrumentId, id, version);
        require(removed==1, "计划已变更或已有执行记录，请重新查询。已执行的计划可暂停");
        return success(true);
    }

    private void requireReady(long tenant, long id) {
        // Only the latest result for each task determines whether a device can return to use.
        boolean failed = Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM (
                SELECT DISTINCT ON (task) result FROM reagent_instrument_event
                WHERE tenant_id=? AND instrument_id=? AND result IN ('合格','不合格','待确认')
                ORDER BY task,id DESC
            ) latest WHERE result IN ('不合格','待确认'))
            """, Boolean.class, tenant, id));
        require(!failed,"仍有待确认或不合格项目，请先确认结果或完成复检");
    }

    @PostMapping("/restore")
    @Transactional
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:maintain')")
    public CommonResult<Boolean> restore(@RequestParam long instrumentId) {
        long tenant=getRequiredTenantId();
        var device=lockInstrument(tenant,instrumentId);
        require("待放行".equals(device.get("state")), "设备状态已变更，请重新查询");
        requireReady(tenant,instrumentId);
        jdbc.update("UPDATE reagent_instrument SET state='在用',enabled=true WHERE tenant_id=? AND id=?",tenant,instrumentId);
        stateEvent(tenant,instrumentId,"待放行","在用");
        return success(true);
    }

    private void stateEvent(long tenant,long id,String before,String after) {
        jdbc.update("""
            INSERT INTO reagent_instrument_event(tenant_id,instrument_id,task,done,result,creator)
            VALUES(?,?,'状态变更',?,?,?)
            """,tenant,id,now().toLocalDate(),before+" → "+after,getLoginUserId());
    }

    @GetMapping("/plans")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:query')")
    public CommonResult<List<Map<String,Object>>> plans() {
        return success(jdbc.queryForList("""
            SELECT p.id,p.instrument_id,p.task,p.period,p.unit,p.last_done::text,p.due::text,p.active,p.blocking,p.version,
                   e.result AS last_result, CASE WHEN e.result='待确认' THEN e.id END AS pending_id,
                   e.done::text AS event_done,e.performer,e.notes AS event_notes,e.attachment AS event_attachment
            FROM reagent_instrument_plan p
            LEFT JOIN (
                SELECT DISTINCT ON (instrument_id,task) id,instrument_id,task,result,done,performer,notes,attachment
                FROM reagent_instrument_event WHERE tenant_id=? AND result IN ('合格','不合格','待确认')
                ORDER BY instrument_id,task,id DESC
            ) e ON e.instrument_id=p.instrument_id AND e.task=p.task
            WHERE p.tenant_id=? ORDER BY p.active DESC,p.due NULLS LAST,p.id
            """,getRequiredTenantId(),getRequiredTenantId()));
    }

    @GetMapping("/history")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:query')")
    public CommonResult<List<Map<String,Object>>> history(@RequestParam Long instrumentId) {
        return success(jdbc.queryForList("""
            SELECT to_char(starts_at,'YYYY-MM-DD HH24:MI') AS start_time,
                   to_char(coalesce(released_at,ends_at),'YYYY-MM-DD HH24:MI') AS end_time,
                   coalesce(project_no,CASE WHEN purpose='maintenance' THEN '暂停预约' ELSE '非项目' END) AS project,
                   (SELECT string_agg(u.nickname,'、') FROM system_users u WHERE u.tenant_id=b.tenant_id
                    AND u.id::text=ANY(string_to_array(b.operator_ids,','))) AS operators,
                   CASE WHEN cancelled THEN '已取消' WHEN released_at IS NOT NULL THEN '提前结束'
                        WHEN ends_at<=localtimestamp THEN '已结束' WHEN starts_at>localtimestamp THEN '未开始'
                        ELSE '进行中' END AS status
            FROM reagent_instrument_booking b WHERE tenant_id=? AND instrument_id=? ORDER BY starts_at DESC
            """,getRequiredTenantId(),instrumentId));
    }

    @GetMapping("/events")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:query')")
    public CommonResult<List<Map<String,Object>>> events(@RequestParam(required=false) Long instrumentId) {
        return success(jdbc.queryForList("""
            SELECT e.instrument_id,e.task,e.done::text,e.result,e.performer,e.notes,e.attachment,e.next_due::text,u.nickname
            FROM reagent_instrument_event e LEFT JOIN system_users u ON u.tenant_id=e.tenant_id AND u.id=e.creator
            WHERE e.tenant_id=? AND (?::bigint IS NULL OR e.instrument_id=?) ORDER BY e.done DESC,e.id DESC
            """,getRequiredTenantId(),instrumentId,instrumentId));
    }

    public record Plan(Long id,Integer version,@NotEmpty List<@NotNull Long> instruments,
            @NotBlank @Size(max=80) String task,@Min(1) @Max(9999) int period,
            @NotBlank String unit,LocalDate due,boolean active,boolean blocking) {}

    @PostMapping("/plan")
    @Transactional
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:maintain')")
    public CommonResult<Integer> plan(@RequestBody @Valid Plan req) {
        long tenant=getRequiredTenantId();
        require(List.of("天","月","年","不定期").contains(req.unit()),"周期单位无效");
        require(req.id()==null || req.instruments().size()==1,"只能逐条修改计划");
        int saved=0;
        for (long id:req.instruments().stream().distinct().sorted().toList()) {
            var device=lockInstrument(tenant,id);
            require(!List.of("退役","转移").contains(device.get("state")),"退役或转移的设备不能配置计划");
            if (req.id()==null) {
                saved+=jdbc.update("""
                    INSERT INTO reagent_instrument_plan(tenant_id,instrument_id,task,period,unit,due,active,blocking)
                    VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(tenant_id,instrument_id,task) DO NOTHING
                    """,tenant,id,req.task().trim(),req.period(),req.unit(),req.due(),req.active(),req.blocking());
            } else {
                saved+=jdbc.update("""
                    UPDATE reagent_instrument_plan SET period=?,unit=?,due=?,active=?,blocking=?,version=version+1
                    WHERE tenant_id=? AND instrument_id=? AND id=? AND version=? AND task=?
                    """,req.period(),req.unit(),req.due(),req.active(),req.blocking(),tenant,id,req.id(),req.version(),req.task());
                require(saved==1,"计划已更新，请刷新");
            }
        }
        return success(saved);
    }

    public record PlanChange(@NotNull Long instrumentId, @NotBlank @Size(max=80) String task,
                             Long id, Integer version, @Min(1) @Max(9999) Integer period,
                             String unit, Boolean active, Boolean blocking, LocalDate due) {}

    public record BatchPlans(String category, boolean create,
                             @NotEmpty List<@Valid @NotNull PlanChange> changes) {}

    @PostMapping("/plans/batch")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:maintain')")
    @Transactional
    public CommonResult<Integer> batchPlans(@RequestBody @Valid BatchPlans req) {
        long tenant = getRequiredTenantId();
        Long[] ids = req.changes().stream().map(PlanChange::instrumentId).distinct().sorted().toArray(Long[]::new);
        var devices = jdbc.queryForList("""
                SELECT id,category,state FROM reagent_instrument
                WHERE tenant_id=? AND state<>'已删除' AND id=ANY(?::bigint[]) ORDER BY id FOR UPDATE
                """, tenant, ids);
        require(devices.size() == ids.length, "仪器不存在，请刷新后重试");
        for (var device : devices) {
            require(!List.of("退役","转移").contains(device.get("state")), "仪器已退役或转移，请刷新后重试");
            require(req.category() == null || req.category().equals(device.get("category")),
                    "仪器分类已变化，请重新选择");
        }
        List<Object[]> params = new java.util.ArrayList<>();
        for (var change : req.changes()) {
            require((change.period() == null) == (change.unit() == null), "请同时填写周期和单位");
            require(change.unit() == null || List.of("天","月","年","不定期").contains(change.unit()), "周期单位无效");
            if (req.create()) {
                require(change.id() == null && change.period() != null && change.active() != null
                        && change.blocking() != null, "请补全新增计划");
                params.add(new Object[]{tenant, change.instrumentId(), change.task().trim(), change.period(),
                        change.unit(), change.due(), change.active(), change.blocking()});
            } else {
                require(change.id() != null && change.version() != null, "缺少原计划信息");
                require(change.period()!=null || change.active()!=null || change.blocking()!=null || change.due()!=null,
                        "请选择修改内容");
                params.add(new Object[]{change.period(), change.unit(), change.due(), change.active(),
                        change.blocking(), tenant, change.instrumentId(), change.id(), change.version(), change.task(), change.due(), change.due()});
            }
        }
        // 唯一键防止重复新增，版本和仪器范围确保只更新预览时选中的计划。
        String sql = req.create() ? """
                INSERT INTO reagent_instrument_plan(tenant_id,instrument_id,task,period,unit,due,active,blocking)
                VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(tenant_id,instrument_id,task) DO NOTHING
                """ : """
                UPDATE reagent_instrument_plan SET period=coalesce(?,period),unit=coalesce(?,unit),
                    due=coalesce(?,due),active=coalesce(?,active),blocking=coalesce(?,blocking),version=version+1
                WHERE tenant_id=? AND instrument_id=? AND id=? AND version=? AND task=?
                AND (?::date IS NULL OR last_done IS NULL OR ?>last_done)
                """;
        for (int count : jdbc.batchUpdate(sql, params)) {
            require(count == 1 || count == java.sql.Statement.SUCCESS_NO_INFO, "计划已变化或到期日期无效，整批未保存，请刷新核对");
        }
        return success(params.size());
    }

    public record Target(long id,int version) {}
    public record Completion(@NotEmpty List<@NotNull Target> targets,@NotNull LocalDate done,
            @NotBlank String performer,@NotBlank String result,String notes,String attachment,LocalDate nextDue,Long pendingId) {}

    @PostMapping("/complete")
    @Transactional
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:maintain')")
    public CommonResult<Boolean> complete(@RequestBody @Valid Completion req) {
        long tenant=getRequiredTenantId();
        require(!req.done().isAfter(now().toLocalDate()),"完成日期不能晚于今天");
        require(List.of("合格","不合格","待确认").contains(req.result()),"请选择检查结果");
        require(req.nextDue()==null || req.nextDue().isAfter(req.done()),"下次到期应晚于完成日期");
        if (req.pendingId()!=null) {
            require(req.targets().size()==1 && !"待确认".equals(req.result()),"请逐条确认最终结果");
        }
        var targets=new java.util.TreeMap<Long,Integer>();
        for(var t:req.targets()) targets.put(t.id(),t.version());
        var plans=jdbc.queryForList("""
            SELECT * FROM reagent_instrument_plan WHERE tenant_id=? AND id=ANY(?::bigint[])
            ORDER BY instrument_id,id
            """,tenant,targets.keySet().toArray(Long[]::new));
        require(plans.size()==req.targets().size(),"计划不存在或已停用");
        for (var p:plans) {
            long id=(Long)p.get("instrument_id");
            var instrument=lockInstrument(tenant,id);
            String state=(String)instrument.get("state");
            require(!List.of("退役","转移").contains(state),"已退役或转移的仪器不能登记");
            require(p.get("last_done")==null || !req.done().isBefore(((java.sql.Date)p.get("last_done")).toLocalDate()),"完成日期早于上次完成日期");
            var pending=jdbc.queryForList("""
                SELECT id FROM (SELECT id,result FROM reagent_instrument_event
                WHERE tenant_id=? AND instrument_id=? AND task=? AND result IN ('合格','不合格','待确认')
                ORDER BY id DESC LIMIT 1) latest WHERE result='待确认'
                """,Long.class,tenant,id,p.get("task"));
            require(java.util.Objects.equals(req.pendingId(),pending.isEmpty()?null:pending.get(0)),
                    "待确认记录有变化，请重新查询后确认");
            require(req.pendingId()!=null || Boolean.TRUE.equals(p.get("active")), "计划已暂停");
            int period=(Integer)p.get("period");
            boolean passed="合格".equals(req.result());
            LocalDate due=!passed ? null : req.nextDue()!=null ? req.nextDue() : switch ((String)p.get("unit")) {
                case "天" -> req.done().plusDays(period);
                case "月" -> req.done().plusMonths(period);
                case "年" -> req.done().plusYears(period);
                default -> null;
            };
            require(jdbc.update("""
                UPDATE reagent_instrument_plan SET version=version+1,last_done=CASE WHEN ? THEN ? ELSE last_done END,
                due=CASE WHEN ? THEN ? ELSE due END WHERE tenant_id=? AND id=? AND version=?
                """,passed,req.done(),passed,due,tenant,p.get("id"),targets.get(p.get("id")))==1,"计划已变化，请刷新");
            if (req.pendingId()!=null) {
                require(jdbc.update("""
                    UPDATE reagent_instrument_event SET result=?,notes=?,attachment=?,next_due=?
                    WHERE tenant_id=? AND instrument_id=? AND task=? AND id=? AND result='待确认'
                      AND done=? AND performer=?
                    """,req.result(),req.notes(),req.attachment(),due,tenant,id,p.get("task"),req.pendingId(),
                        req.done(),req.performer())==1,"原登记信息已变化，请重新查询");
            } else jdbc.update("""
                INSERT INTO reagent_instrument_event(tenant_id,instrument_id,task,done,result,performer,notes,attachment,next_due,creator)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                """,tenant,id,p.get("task"),req.done(),req.result(),req.performer(),req.notes(),req.attachment(),due,getLoginUserId());
            if ("不合格".equals(req.result()) && "在用".equals(state)) {
                jdbc.update("UPDATE reagent_instrument SET enabled=false,state='待放行' WHERE tenant_id=? AND id=?",tenant,id);
                stateEvent(tenant,id,state,"待放行");
            }
        }
        return success(true);
    }

    @GetMapping("/schedule")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:query')")
    public CommonResult<List<Map<String, Object>>> schedule(
            @RequestParam String from, @RequestParam String to) {
        LocalDateTime start = LocalDateTime.parse(from);
        LocalDateTime end = LocalDateTime.parse(to);
        require(end.isAfter(start) && !end.isAfter(start.plusDays(93)), "查询时间范围应在93天以内");
        var rows = jdbc.queryForList("""
                SELECT b.id,b.tenant_id,b.instrument_id,b.item_id,b.clinical_id,b.project_no,b.clinical_number,
                       b.purpose,b.operator_ids,b.creator_id,b.created_at,b.starts_at,b.ends_at,b.released_at,
                       b.category,b.notes,b.cancelled,b.version, COALESCE((
                  SELECT string_agg(u.nickname, '、' ORDER BY u.id) FROM system_users u
                  WHERE u.tenant_id=b.tenant_id AND u.id::text=ANY(string_to_array(b.operator_ids, ','))
                ), '') AS operator_names
                FROM reagent_instrument_booking b
                WHERE b.tenant_id=? AND b.starts_at<? AND b.ends_at>?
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
        require(!"maintenance".equals(req.purpose()), "请在预约管理中设置暂停时段");
        requireDictionary("reagent_instrument_purpose", req.purpose());
        Map<String, Object> existing = req.id() == null ? null : lockBooking(tenant, req.id());
        if (existing != null) {
            requireEditable(existing);
            require(java.util.Objects.equals(req.version(), existing.get("version")), "预约已被更新，请刷新后重试");
            require((existing.get("starts_at") == null || now().isBefore(time(existing, "starts_at"))
                    || (java.util.Objects.equals(req.instrumentId(), existing.get("instrument_id"))
                        && java.util.Objects.equals(req.startsAt(), time(existing, "starts_at"))
                        && req.endsAt() != null && !req.endsAt().isBefore(time(existing, "ends_at")))), "进行中的预约只能延长或提前释放");
        }
        List<Long> operators = req.operatorIds() == null ? List.of() : req.operatorIds().stream().distinct().toList();
        require(operators.size() <= 30, "最多选择30名实验员");
        operators.forEach(id -> requireUser(tenant, id));
        var item = req.itemId() == null ? null : items.selectById(req.itemId());
        require(req.itemId() == null || (item != null && Integer.valueOf(0).equals(item.getStatus())), "项目号不可用");
        require(!"project".equals(req.purpose()) || item != null, "请选择项目号");
        var clinical = item == null || item.getClinicalId() == null ? null : clinicals.selectById(item.getClinicalId());
        require(req.clinicalId() == null || (clinical != null && req.clinicalId().equals(clinical.getId())),
                "临床方案与项目号不匹配");
        Long clinicalId = clinical == null ? null : clinical.getId();
        String clinicalNumber = clinical == null ? null : clinical.getNumber();
        String project = item == null ? null : item.getBaseId();
        require(!operators.isEmpty(), "请选择实验员");
        var instrument = lockInstrument(tenant, req.instrumentId());
        require(Boolean.TRUE.equals(instrument.get("enabled")), "仪器已停用");
        checkWindow(req.startsAt(), req.endsAt());
        require(req.endsAt().isAfter(now()), "结束时间不能早于当前时间");
        require(existing != null && existing.get("starts_at") != null
                && java.util.Objects.equals(req.startsAt(), time(existing, "starts_at")) || !req.startsAt().isBefore(now().withSecond(0).withNano(0)),
                "开始时间不能早于当前时间");
        require(Boolean.TRUE.equals(instrument.get("bookable")), "该仪器未开放预约");
        require(!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM reagent_instrument_plan WHERE tenant_id=? AND instrument_id=?
                AND active AND blocking AND due+1 < ?)
                """,Boolean.class,tenant,req.instrumentId(),req.endsAt())), "预约时段超过检查维护有效期");
        checkConflict(tenant, req.instrumentId(), req.id(), req.startsAt(), req.endsAt());
        String category = (String) instrument.get("category");
        String operatorIds = String.join(",", operators.stream().map(String::valueOf).toList());
        if (existing == null) {
            return success(jdbc.queryForObject("""
                    INSERT INTO reagent_instrument_booking
                    (tenant_id,instrument_id,item_id,clinical_id,project_no,clinical_number,purpose,
                    operator_ids,starts_at,ends_at,category,notes,creator_id)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id
                    """, Long.class, tenant, req.instrumentId(), req.itemId(), clinicalId, project, clinicalNumber,
                    req.purpose(), operatorIds, req.startsAt(), req.endsAt(), category,
                    req.notes(), user));
        }
        jdbc.update("""
                UPDATE reagent_instrument_booking SET instrument_id=?,item_id=?,clinical_id=?,project_no=?,
                clinical_number=?,purpose=?,operator_ids=?,starts_at=?,ends_at=?,category=?,notes=?,version=version+1 WHERE tenant_id=? AND id=?
                """, req.instrumentId(), req.itemId(), clinicalId, project, clinicalNumber, req.purpose(),
                operatorIds, req.startsAt(), req.endsAt(), category, req.notes(),
                tenant, req.id());
        return success(req.id());
    }

    @DeleteMapping("/booking/{id}")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:write')")
    @Transactional
    public CommonResult<Boolean> deleteBooking(@PathVariable long id, @RequestParam int version) {
        long tenant = getRequiredTenantId();
        lockBooking(tenant, id);
        return deleteFutureSlot(tenant, id, version, false);
    }

    @DeleteMapping("/downtime/{id}/pending")
    @PreAuthorize("@ss.hasPermission('reagent:instrument-booking:maintain')")
    @Transactional
    public CommonResult<Boolean> deleteFutureDowntime(@PathVariable long id, @RequestParam int version) {
        return deleteFutureSlot(getRequiredTenantId(), id, version, true);
    }

    private CommonResult<Boolean> deleteFutureSlot(long tenant, long id, int version, boolean downtime) {
        int count = jdbc.update("""
                DELETE FROM reagent_instrument_booking
                WHERE tenant_id=? AND id=? AND version=? AND (purpose='maintenance')=?
                  AND starts_at>? AND released_at IS NULL
                """, tenant, id, version, downtime, now());
        require(count == 1, "记录已变更或时段已开始，无法删除，请重新查询");
        return success(true);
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
        require(req.endsAt().isAfter(now()), "暂停时段已结束");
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
        require(!rows.isEmpty(), "暂停预约记录不存在");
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
        require(!"maintenance".equals(row.get("purpose")), "请在预约管理中调整暂停时段");
        Long user = getLoginUserId();
        require(user.equals(row.get("creator_id"))
                || List.of(((String) row.get("operator_ids")).split(",")).contains(user.toString()),
                "仅预约人或实验员可调整该预约");
        return row;
    }

    private Map<String, Object> lockInstrument(long tenant, long id) {
        var rows = jdbc.queryForList("SELECT * FROM reagent_instrument WHERE tenant_id=? AND id=? AND state<>'已删除' FOR UPDATE",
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
