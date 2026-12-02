package cn.iocoder.yudao.module.reagent.service;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.reagent.dal.dataobject.ReagentBaseFlatDO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.ReagentInboundFlatDTO;
import cn.iocoder.yudao.module.reagent.dal.mysql.ReagentBaseFlatMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.ReagentFlatSourceMapper;
import cn.iocoder.yudao.module.system.sync.erp.dal.mysql.StgPmMapper;
import cn.iocoder.yudao.module.system.sync.erp.dto.ErpItemCategoryDTO;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 从共享 ERP 中间库刷新试剂入库快照和基础数据。 */
@Service
@Slf4j
public class ReagentBaseFlatSyncServiceImpl implements ReagentBaseFlatSyncService {

    /** 从规格文本抠货号："货号：xxx"（到分隔符前） */
    private static final Pattern CAT_NO_PATTERN = Pattern.compile("货号\\s*[:：]\\s*([^，,；;\\s]+)");

    @Resource
    private ReagentFlatSourceMapper reagentFlatSourceMapper;

    @Resource
    private StgPmMapper stgPmMapper;

    @Resource
    private TransactionTemplate transactionTemplate;

    @Resource
    private ReagentBaseFlatMapper reagentBaseFlatMapper;

    @Resource
    private RedissonClient redissonClient;

    @Override
    public String sync(String param) {
        var lock = redissonClient.getLock("reagent:erp:inbound-snapshot");
        if (!lock.tryLock()) {
            return "失败: 试剂同步正在运行";
        }
        try {
            return syncSnapshot(param);
        } finally {
            lock.unlock();
        }
    }

    private String syncSnapshot(String param) {
        String p = StrUtil.nullToEmpty(param).trim();
        boolean full = StrUtil.startWithIgnoreCase(p, "full:") || p.equalsIgnoreCase("full");
        String keywordParam = p.equalsIgnoreCase("full") ? "" : (full ? StrUtil.removePrefixIgnoreCase(p, "full:") : p);
        String[] keywords = parseKeywords(keywordParam);
        if (keywords.length == 0) {
            return "失败: 处理参数为空，请填写分类关键词（如 试剂,标准品；全量加 full: 前缀）";
        }
        Set<String> catKeys = resolveReagentCategoryKeys(stgPmMapper.selectItemCategoryAll(), keywords);
        if (catKeys.isEmpty()) {
            return "失败: ERP 中间库未识别到试剂分类（关键词 " + Arrays.toString(keywords) + "）";
        }
        // 中间库使用独立数据源，先读取，再进入正式库事务。
        List<ReagentInboundFlatDTO> staged = reagentFlatSourceMapper.selectStagedInbound();
        if (staged.isEmpty()) {
            return "失败: ERP 中间库没有试剂仓库入库明细";
        }
        return transactionTemplate.execute(status -> refresh(staged, catKeys, full));
    }

    private String refresh(List<ReagentInboundFlatDTO> staged, Set<String> catKeys, boolean full) {
        reagentFlatSourceMapper.lockSnapshot();
        long batch = System.currentTimeMillis();
        for (List<ReagentInboundFlatDTO> part : CollUtil.split(staged, 500)) {
            reagentFlatSourceMapper.upsertSnapshot(part, batch);
        }
        List<ReagentInboundFlatDTO> rows = reagentFlatSourceMapper.selectSnapshotBatch(batch);
        List<ReagentBaseFlatDO> list = new ArrayList<>(rows.size());
        for (ReagentInboundFlatDTO r : rows) {
            String catKey = StrUtil.trimToNull(r.getCategoryKey());
            if (catKey == null || !catKeys.contains(catKey)) {
                continue;
            }
            if (StrUtil.isBlank(r.getSrcLineId())) {
                continue;
            }
            list.add(ReagentBaseFlatDO.builder()
                    .basId(StrUtil.trimToNull(r.getBasId()))
                    .reagentCode(StrUtil.trimToNull(r.getItemCode()))
                    .reagentName(StrUtil.trimToNull(r.getItemName()))
                    .vendor(StrUtil.trimToNull(r.getVendorName()))
                    .brand(StrUtil.trimToNull(r.getBrand()))
                    .warehouse(StrUtil.trimToNull(r.getWarehouseName()))
                    .catNo(cleanCatNo(r.getSpec()))
                    .spec(StrUtil.trimToNull(r.getSpec()))
                    .lotNo(StrUtil.trimToNull(r.getBatchNo()))
                    .expireDate(cleanExpireDate(r.getExpireDate()))
                    .amountLeft(r.getAmountLeft() == null ? null : r.getAmountLeft().toPlainString())
                    .storageLocation(StrUtil.trimToNull(r.getStorageLocation()))
                    .storageTemp(null)
                    .itemCategory(StrUtil.trimToNull(r.getItemCategory()))
                    .categoryKey(catKey)
                    .srcLineId(r.getSrcLineId())
                    .srcReceiptId(StrUtil.trimToNull(r.getSrcReceiptId()))
                    .status(0)
                    .syncBatch(batch)
                    .syncTime(LocalDateTime.now())
                    .build());
        }
        // 3) 按 src_line_id 分批 upsert
        int upserted = 0;
        for (List<ReagentBaseFlatDO> part : CollUtil.split(list, 500)) {
            upserted += reagentBaseFlatMapper.batchUpsertFlat(part);
        }
        int disabled = 0;
        String fullResult = "";
        if (full) {
            long missing = reagentFlatSourceMapper.countExistingLinesMissingFromBatch(batch);
            if (!list.isEmpty()) {
                disabled = reagentBaseFlatMapper.disableExcludedSnapshotLines(batch);
            }
            fullResult = "，停用已确认不匹配 " + disabled + " 行，保留本批未覆盖的历史记录 " + missing + " 行";
            if (list.isEmpty()) {
                fullResult += "（无分类命中，跳过停用）";
            }
        }
        log.info("[reagent-base-flat-sync][{}] {}完成：入库快照 {} 行，命中试剂分类 {} 行，落地 {} 行，停用 {} 行",
                batch, full ? "全量" : "增量", rows.size(), list.size(), upserted, disabled);
        return "试剂同步完成：入库单明细 " + rows.size() + " 行，命中试剂分类 " + list.size()
                + " 行，落地 " + upserted + " 行" + fullResult;
    }

    private Set<String> resolveReagentCategoryKeys(List<ErpItemCategoryDTO> nodes, String[] keywords) {
        Map<String, List<String>> children = new HashMap<>();
        Deque<String> pending = new ArrayDeque<>();
        for (ErpItemCategoryDTO node : nodes) {
            String key = StrUtil.trimToNull(node.getCatKey());
            if (key == null) {
                continue;
            }
            children.computeIfAbsent(StrUtil.trimToNull(node.getParentKey()), parent -> new ArrayList<>()).add(key);
            if (StrUtil.isNotBlank(node.getCatName()) && containsKeyword(node.getCatName(), keywords)) {
                pending.add(key);
            }
        }
        Set<String> keys = new HashSet<>();
        while (!pending.isEmpty()) {
            String key = pending.removeFirst();
            if (keys.add(key)) {
                pending.addAll(children.getOrDefault(key, List.of()));
            }
        }
        return keys;
    }

    /** 分类名是否命中任一关键词（忽略大小写） */
    private boolean containsKeyword(String name, String[] keywords) {
        for (String kw : keywords) {
            if (StrUtil.containsIgnoreCase(name, kw)) {
                return true;
            }
        }
        return false;
    }

    /** 解析任务参数为关键词数组：逗号/顿号/分号/空格分隔；空参返回空数组（由调用方报错） */
    private String[] parseKeywords(String param) {
        if (StrUtil.isBlank(param)) {
            return new String[0];
        }
        List<String> list = new ArrayList<>();
        for (String p : param.split("[,，、;；\\s]+")) {
            if (StrUtil.isNotBlank(p)) {
                list.add(p.trim());
            }
        }
        return list.toArray(new String[0]);
    }

    /** 从规格文本抠货号："货号：xxx"（到分隔符前）；NA/无/空 → null */
    private String cleanCatNo(String spec) {
        if (StrUtil.isBlank(spec)) {
            return null;
        }
        Matcher m = CAT_NO_PATTERN.matcher(spec);
        if (m.find()) {
            String v = m.group(1).trim();
            if ("NA".equalsIgnoreCase(v) || "无".equals(v) || "-".equals(v)) {
                return null;
            }
            return v;
        }
        return null;
    }

    /** 过期日期清洗：NA/无/空 → null */
    private String cleanExpireDate(String expire) {
        if (StrUtil.isBlank(expire)) {
            return null;
        }
        String t = expire.trim();
        if ("NA".equalsIgnoreCase(t) || "无".equals(t) || "-".equals(t)) {
            return null;
        }
        return t;
    }

}
