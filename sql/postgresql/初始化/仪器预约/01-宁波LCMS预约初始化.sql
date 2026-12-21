-- 前置：先执行增量/2026-12-15-reagent-instrument-booking.sql。
-- 测试、正式通用。只补缺少的全局字典和宁波仪器，不覆盖同编号档案或重新开启已关闭的设备。
-- Instrument Inventory List.xlsx / 主表 372–381。人员按目标租户唯一启用邮箱前缀匹配。
BEGIN;
SET LOCAL search_path TO public;
SET LOCAL lock_timeout = '5s';
CREATE TEMP TABLE _lcms_tenant ON COMMIT DROP AS
SELECT id FROM system_tenant WHERE name='宁波' AND deleted=0 AND status=0;
DO $check$
BEGIN
    IF (SELECT count(*) FROM _lcms_tenant) <> 1 THEN
        RAISE EXCEPTION '需要唯一启用的宁波租户，请核对租户名称及状态';
    END IF;
    IF (SELECT count(DISTINCT type) FROM system_dict_type WHERE deleted=0 AND status=0
        AND type IN ('reagent_instrument_category','reagent_instrument_purpose')) <> 2 THEN
        RAISE EXCEPTION '请先确认模块结构脚本已执行，仪器分类及预约用途字典类型已启用';
    END IF;
END $check$;

LOCK TABLE system_dict_data IN SHARE ROW EXCLUSIVE MODE;
CREATE TEMP TABLE _lcms_dict (kind text, seq integer, label text, value text, PRIMARY KEY(kind,value)) ON COMMIT DROP;
INSERT INTO _lcms_dict VALUES
    ('reagent_instrument_category',1,'液质联用仪','lc_ms_ms'),
    ('reagent_instrument_category',2,'高效液相色谱仪','hplc'),
    ('reagent_instrument_category',3,'其他仪器','other'),
    ('reagent_instrument_category',10,'移液器','pipette'),
    ('reagent_instrument_category',10,'冰箱及冷库','freezer'),
    ('reagent_instrument_category',10,'温度监测','temperature'),
    ('reagent_instrument_category',10,'离心机','centrifuge'),
    ('reagent_instrument_category',10,'酶标仪','reader'),
    ('reagent_instrument_category',10,'天平与砝码','balance'),
    ('reagent_instrument_category',10,'生物安全柜','cabinet'),
    ('reagent_instrument_category',10,'洗板机','washer'),
    ('reagent_instrument_category',10,'混匀与振荡','mixer'),
    ('reagent_instrument_category',10,'量测容器','measure'),
    ('reagent_instrument_purpose',1,'项目实验','project'),
    ('reagent_instrument_purpose',2,'调试','debug'),
    ('reagent_instrument_purpose',3,'验证','validation'),
    ('reagent_instrument_purpose',4,'培训','training');
DO $check$
BEGIN
    IF EXISTS (SELECT 1 FROM system_dict_data d JOIN _lcms_dict s
        ON s.kind=d.dict_type AND s.value=d.value WHERE d.deleted=0 AND d.status<>0) THEN
        RAISE EXCEPTION '存在已停用的同值仪器字典，请核对后再初始化';
    END IF;
END $check$;
INSERT INTO system_dict_data(id,sort,label,value,dict_type,status,color_type)
SELECT nextval('system_dict_data_seq'),s.seq,s.label,s.value,s.kind,0,''
FROM _lcms_dict s WHERE NOT EXISTS (
    SELECT 1 FROM system_dict_data d WHERE d.dict_type=s.kind AND d.value=s.value AND d.deleted=0
);

-- 源数据仅在本条语句内生效，不依赖会话中的同名临时表。
WITH source_rows(name,english_name,code,model,manufacturer,location,grade,serial_no,
                 source_row,primary_name,secondary_name) AS (
VALUES
    ('液相色谱串联质谱','LC-MS/MS','LCMS-01','Nexera XR/SCIEX Triple Quad 6500+','岛津/SCIEX','412-2','C','L20455903488 /L20225947248 /L20205923493  /L20435911229 /L20435910605 /L20585901303 /DZ240182107',372,'Kecheng Wang','Ting Zhu'),
    ('液相色谱串联质谱','LC-MS/MS','LCMS-02','Nexera XR/SCIEX  QTRAP 6500+','岛津/SCIEX','412-2','C','L20455903994/L20225990028/ L20215826167 /L20435912568/ L20435912558/L20585901304 /L22806130847/  DY257862009',373,'Kecheng Wang','Ting Zhu'),
    ('液相色谱串联质谱','LC-MS/MS','LCMS-03','Nexera XR/SCIEX Triple Quad 6500+','岛津/SCIEX','412-2','C','L20645550393/L20225550655 /L20215553141 /L20435554126 /L20435554125 /CF23561709',374,'Kecheng Wang','Ting Zhu'),
    ('液相色谱串联质谱','LC-MS/MS','LCMS-04','Nexera XR/SCIEX Triple Quad 6500+','岛津/SCIEX','412-2','C',E'L20456104838/L20355974461/L20214503221/L20434550902/\nL20434550903/L20586001360/DZ242442112',375,'Kecheng Wang','Ting Zhu'),
    ('液相色谱串联质谱','LC-MS/MS','LCMS-05','Nexera XR/SCIEX Triple Quad 6500+','岛津/SCIEX','412-2','C','L22786330876/L20586201443/L22826231897/L20216332152/L20216240830/L22796332152/L23136332270/L23136332277/DZ244552205',376,'Kecheng Wang','Ting Zhu'),
    ('液相色谱串联质谱','LC-MS/MS','LCMS-06','Nexera XR/SCIEX  QTRAP 6500+','岛津/SCIEX','412-6','C',E'L20456104830/L20234915950/\nL20214807473/L20436110331/ \nL20436110332/ L20586201415/\nDY265722405/',377,'Kecheng Wang','Ting Zhu'),
    ('液相色谱串联质谱','LC-MS/MS','LCMS-07','Nexera XR/SCIEX  QTRAP 6500+','岛津/SCIEX','412-6','C',E'L22786330976/L22826332532 \nL20216341516 /L23136333019 /\n L23136332881 /L20586201445/\nDY266502410',378,'Kecheng Wang','Ting Zhu'),
    ('液相色谱串联质谱','LC-MS/MS','LCMS-08','Nexera XR/SCIEX Triple Quad 6500+','岛津/SCIEX','412-6','C','L22786431248/ L22826332425/ L20216341373 /L23136333220 /L23136333223 /L20586201449/DZ250452311',379,'Kecheng Wang','Ting Zhu'),
    ('液相色谱串联质谱','LC-MS/MS','LCMS-09','Nexera XR/SCIEX  QTRAP 6500+','岛津/SCIEX','412-6','C',E'L23236301196/\nL22796433491/\nL20565471585/\nL23136433558/\nL23136433560/\nL20586301469/\nDY256502002',380,NULL,NULL),
    ('液相色谱串联质谱','LC-MS/MS','LCMS-10','Nexera XR/SCIEX Triple Quad 6500+','岛津/SCIEX','412-6','C',E'L20586301468/\nL23136433561/\nL23136433563/\nL20565170764/\nL22796433493/\nL23236301191/\nDZ228982012',381,'Kecheng Wang','Ting Zhu')
), owners AS (
    SELECT lower(split_part(u.email,'@',1)) AS account, min(u.id) AS id
    FROM system_users u JOIN _lcms_tenant t ON t.id=u.tenant_id
    WHERE u.deleted=0 AND u.status=0 AND u.email LIKE '%@%'
    GROUP BY 1 HAVING count(*)=1
), inserted AS (
INSERT INTO reagent_instrument(tenant_id,site,code,name,english_name,category,model,manufacturer,
    location,grade,serial_no,owner_id,secondary_id,primary_label,secondary_label,state,enabled,
    bookable,source_row,original_code)
SELECT t.id,'',s.code,s.name,s.english_name,'lc_ms_ms',s.model,s.manufacturer,s.location,s.grade,
    s.serial_no,a.id,b.id,CASE WHEN a.id IS NULL THEN s.primary_name END,
    CASE WHEN b.id IS NULL THEN s.secondary_name END,'在用',true,true,s.source_row,s.code
FROM source_rows s CROSS JOIN _lcms_tenant t
LEFT JOIN owners a ON a.account=regexp_replace(lower(trim(s.primary_name)), '[[:space:]]+', '.', 'g')
LEFT JOIN owners b ON b.account=regexp_replace(lower(trim(s.secondary_name)), '[[:space:]]+', '.', 'g')
WHERE NOT EXISTS (SELECT 1 FROM reagent_instrument i WHERE i.tenant_id=t.id AND i.code=s.code)
ORDER BY s.code ON CONFLICT (tenant_id,code) DO NOTHING
RETURNING *
), inventory AS (
    SELECT i.*,false AS newly_added FROM reagent_instrument i
    JOIN _lcms_tenant t ON t.id=i.tenant_id JOIN source_rows s ON s.code=i.code
    UNION ALL
    SELECT i.*,true AS newly_added FROM inserted i
)

-- 核对 10 台设备。已存在的同编号设备保留原状态及序列号，差异单独标识。
SELECT i.tenant_id,i.code,i.newly_added,i.model,i.location,i.state,i.enabled,i.bookable,
    i.serial_no IS DISTINCT FROM s.serial_no AS serial_mismatch,
    i.owner_id,i.secondary_id,i.primary_label,i.secondary_label
FROM inventory i JOIN source_rows s ON s.code=i.code
ORDER BY i.code;
COMMIT;
