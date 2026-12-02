BEGIN;

CREATE TABLE IF NOT EXISTS public.reagent_erp_inbound_snapshot (
    src_line_id text PRIMARY KEY,
    src_receipt_id text NOT NULL,
    bas_id text,
    vendor_name text,
    warehouse_name text NOT NULL,
    item_code text,
    item_name text,
    brand text,
    spec text,
    batch_no text,
    expire_date text,
    qty numeric,
    storage_location text,
    item_category text,
    category_key text,
    amount_left numeric NOT NULL
);

ALTER TABLE public.reagent_erp_inbound_snapshot
    ADD COLUMN IF NOT EXISTS last_refresh_batch bigint;

COMMENT ON TABLE public.reagent_erp_inbound_snapshot IS '试剂模块 ERP 入库快照，按来源入库明细 ID 写入';

-- 只使用执行环境自身的 MES 数据。重复执行时保留快照中已有的记录。
DO $$
DECLARE
    inbound_table regclass := coalesce(to_regclass('mes.mes_pm_inbound'), to_regclass('public.mes_pm_inbound'));
    line_table regclass := coalesce(to_regclass('mes.mes_pm_inbound_line'), to_regclass('public.mes_pm_inbound_line'));
    inserted bigint;
BEGIN
    IF inbound_table IS NULL OR line_table IS NULL THEN
        RAISE NOTICE '未找到 MES 入库单表，已建快照表，跳过历史回填';
        RETURN;
    END IF;

    EXECUTE format($sql$
        INSERT INTO public.reagent_erp_inbound_snapshot (
            src_line_id, src_receipt_id, bas_id, vendor_name, warehouse_name,
            item_code, item_name, brand, spec, batch_no, expire_date, qty,
            storage_location, item_category, category_key, amount_left
        )
        SELECT l.src_line_id, l.src_receipt_id, h.bas_id, h.vendor_name, h.warehouse_name,
               l.item_code, l.item_name, l.brand, l.spec, l.batch_no, l.expire_date, l.qty,
               l.storage_location, l.item_category, nullif(btrim(l.category_key), ''),
               coalesce(l.remaining_qty, l.qty, 0)
        FROM %s l
        JOIN %s h ON h.src_receipt_id = l.src_receipt_id
        WHERE nullif(btrim(l.src_line_id), '') IS NOT NULL
          AND nullif(btrim(l.src_receipt_id), '') IS NOT NULL
          AND h.warehouse_name IN ('宁波试剂仓库', '上海试剂仓库')
        ON CONFLICT (src_line_id) DO NOTHING
    $sql$, line_table, inbound_table);

    GET DIAGNOSTICS inserted = ROW_COUNT;
    RAISE NOTICE '试剂入库快照回填 % 行', inserted;
END
$$;

-- Disable the MES menu subtree. Preserve menu IDs, role grants and historical data.
WITH RECURSIVE mes_menu(id) AS (
    SELECT id FROM system_menu
    WHERE parent_id=0 AND path='/mes' AND type=1 AND deleted=0
    UNION
    SELECT child.id FROM system_menu child
    JOIN mes_menu parent ON parent.id=child.parent_id
    WHERE child.deleted=0
)
UPDATE system_menu
SET status=1, update_time=CURRENT_TIMESTAMP
WHERE id IN (SELECT id FROM mes_menu) AND status<>1;

COMMIT;
