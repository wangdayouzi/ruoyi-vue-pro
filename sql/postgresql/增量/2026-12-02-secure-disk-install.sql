-- 上海、宁波安全盘一键安装（PostgreSQL）
-- 从当前 search_path 使用现有 system_tenant，先确认客户端连接的是应用数据库。
-- 宁波 V 版本未确认时保留 NULL，脚本仍会完成两地绑定和上海初始化。
-- 拿到宁波正式表单后，将 ningbo_version 改成对应版本再执行同一文件。
BEGIN;

CREATE TABLE IF NOT EXISTS form_secure_instrument_option (
    tenant_id bigint NOT NULL,
    instrument varchar(128) NOT NULL,
    label varchar(128) NOT NULL,
    sort_order integer NOT NULL CHECK (sort_order >= 0),
    PRIMARY KEY (tenant_id, instrument)
);

CREATE TABLE IF NOT EXISTS form_secure_site (
    tenant_id bigint PRIMARY KEY,
    site varchar(16) NOT NULL UNIQUE CHECK (site IN ('SHANGHAI', 'NINGBO')),
    number_prefix varchar(32) NOT NULL CHECK (number_prefix ~ '^[A-Z][A-Z0-9]*(-[A-Z0-9]+)*$'),
    CHECK (site <> 'SHANGHAI' OR number_prefix = 'SD-A')
);

CREATE TABLE IF NOT EXISTS form_secure_rule (
    id bigserial PRIMARY KEY, tenant_id bigint NOT NULL, category varchar(64) NOT NULL,
    instrument varchar(128) NOT NULL, path varchar(512) NOT NULL,
    permissions jsonb NOT NULL, enabled boolean NOT NULL
);

CREATE TABLE IF NOT EXISTS form_secure_template (
    tenant_id bigint PRIMARY KEY, content bytea NOT NULL
);
CREATE TABLE IF NOT EXISTS form_secure_counter (
    tenant_id bigint NOT NULL, issue_year integer NOT NULL,
    next_no integer NOT NULL CHECK (next_no > 0), version integer NOT NULL,
    initialized_by bigint NOT NULL, initialized_at timestamptz NOT NULL DEFAULT now(),
    source varchar(200) NOT NULL, PRIMARY KEY(tenant_id,issue_year)
);
CREATE TABLE IF NOT EXISTS form_secure_application (
    id bigserial PRIMARY KEY, tenant_id bigint NOT NULL, applicant_id bigint NOT NULL,
    request_id uuid NOT NULL, form_no varchar(40) NOT NULL, issue_year integer NOT NULL,
    sequence_no integer NOT NULL, project varchar(40) NOT NULL, accounts varchar(200) NOT NULL,
    category varchar(64) NOT NULL, instrument varchar(128) NOT NULL, path text NOT NULL,
    permissions jsonb NOT NULL, pdf bytea NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, applicant_id, request_id), UNIQUE (tenant_id,form_no),
    UNIQUE (tenant_id,issue_year,sequence_no)
);
CREATE INDEX IF NOT EXISTS idx_form_secure_my_application ON form_secure_application(tenant_id,applicant_id,id DESC);

ALTER TABLE form_secure_rule ADD COLUMN IF NOT EXISTS deleted boolean NOT NULL DEFAULT false;
ALTER TABLE form_secure_rule ADD COLUMN IF NOT EXISTS path_editable boolean NOT NULL DEFAULT false;

CREATE OR REPLACE FUNCTION pg_temp.secure_disk_permissions(legacy text) RETURNS jsonb
LANGUAGE sql IMMUTABLE STRICT AS $fn$
    SELECT COALESCE(jsonb_agg(
        CASE WHEN item ~ '^读取[①-⑤]$' THEN 'R' || strpos('①②③④⑤',right(item,1))
             WHEN item ~ '^写入[①-⑥]$' THEN 'W' || strpos('①②③④⑤⑥',right(item,1))
             ELSE item END ORDER BY ordinal), '[]'::jsonb)
    FROM regexp_split_to_table(legacy, '[,，、]') WITH ORDINALITY AS parts(raw,ordinal)
    CROSS JOIN LATERAL (SELECT btrim(raw) AS item) AS cleaned
$fn$;

DO $migration$
BEGIN
    IF pg_typeof((SELECT permissions FROM form_secure_rule LIMIT 1)) <> 'jsonb'::regtype THEN
        ALTER TABLE form_secure_rule ALTER COLUMN permissions TYPE jsonb
            USING pg_temp.secure_disk_permissions(permissions::text);
    END IF;
    IF pg_typeof((SELECT permissions FROM form_secure_application LIMIT 1)) <> 'jsonb'::regtype THEN
        ALTER TABLE form_secure_application ALTER COLUMN permissions TYPE jsonb
            USING pg_temp.secure_disk_permissions(permissions::text);
    END IF;
END $migration$;
DO $index$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_index WHERE indexrelid=to_regclass('uq_form_secure_rule') AND indpred IS NULL) THEN
        DROP INDEX uq_form_secure_rule;
    END IF;
END $index$;
CREATE UNIQUE INDEX IF NOT EXISTS uq_form_secure_rule ON form_secure_rule(tenant_id,category,instrument,path) WHERE NOT deleted;

ALTER TABLE form_secure_application ALTER COLUMN form_no DROP NOT NULL;
ALTER TABLE form_secure_application ALTER COLUMN form_no TYPE varchar(64);
ALTER TABLE form_secure_application ALTER COLUMN issue_year DROP NOT NULL;
ALTER TABLE form_secure_application ALTER COLUMN sequence_no DROP NOT NULL;
ALTER TABLE form_secure_application ALTER COLUMN pdf DROP NOT NULL;
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS suggested_sequence integer;
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS issued_at timestamptz;
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS issued_by bigint;
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS voided_at timestamptz;
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS voided_by bigint;
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS void_reason varchar(200);
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS replaced_by bigint;
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS people_ids jsonb NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS rule_ids jsonb NOT NULL DEFAULT '[]'::jsonb;
UPDATE form_secure_application SET issued_at=created_at WHERE form_no IS NOT NULL AND issued_at IS NULL;
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS applicant_name text;
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS participant_names jsonb NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE form_secure_application ADD COLUMN IF NOT EXISTS approver_name text;
DO $submit_migration$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_attribute
        WHERE attrelid='form_secure_application'::regclass AND attname='submitted_at' AND NOT attisdropped
    ) THEN
        ALTER TABLE form_secure_application ADD COLUMN submitted_at timestamptz;
        UPDATE form_secure_application SET submitted_at=created_at;

    END IF;
END
$submit_migration$;
CREATE INDEX IF NOT EXISTS idx_form_secure_issued ON form_secure_application(tenant_id,issued_at) WHERE form_no IS NOT NULL;

LOCK TABLE system_menu IN SHARE ROW EXCLUSIVE MODE;
DO $$
DECLARE
    root_id bigint;
    disk_id bigint;
    menu_id bigint;
    item record;
BEGIN
    PERFORM setval('system_menu_seq', GREATEST((SELECT COALESCE(MAX(id),1) FROM system_menu),
        (SELECT last_value FROM system_menu_seq)),true);
    SELECT id INTO root_id FROM system_menu WHERE parent_id=0 AND path='/form-management' AND deleted=0;
    IF root_id IS NULL THEN
        root_id := nextval('system_menu_seq');
        INSERT INTO system_menu(id,name,permission,type,sort,parent_id,path,icon,status,visible,keep_alive,always_show,creator,updater,deleted)
        VALUES(root_id,'表单管理','',1,55,0,'/form-management','ep:document',0,true,true,true,'1','1',0);
    END IF;
    SELECT id INTO disk_id FROM system_menu WHERE parent_id=root_id AND path='secure-disk' AND deleted=0;
    IF disk_id IS NULL THEN
        disk_id := nextval('system_menu_seq');
        INSERT INTO system_menu(id,name,permission,type,sort,parent_id,path,icon,status,visible,keep_alive,always_show,creator,updater,deleted)
        VALUES(disk_id,'安全盘','',1,1,root_id,'secure-disk','ep:folder',0,true,true,true,'1','1',0);
    END IF;
    FOR item IN SELECT * FROM (VALUES ('安全盘申请','apply','SecureDiskApply',1),('规则配置','manage','SecureDiskManage',2))
         AS entries(label,slug,component_name,sort)
    LOOP
        IF NOT EXISTS (SELECT 1 FROM system_menu WHERE deleted=0 AND parent_id=disk_id AND path=item.slug) THEN
            menu_id := nextval('system_menu_seq');
            INSERT INTO system_menu(id,name,permission,type,sort,parent_id,path,icon,component,component_name,status,visible,keep_alive,always_show,creator,updater,deleted)
            VALUES(menu_id,item.label,'form:secure-disk:'||item.slug,2,item.sort,disk_id,item.slug,'',
                'form/secure-disk/'||item.slug,item.component_name,0,true,false,true,'1','1',0);
        END IF;
    END LOOP;
    UPDATE system_menu SET name='安全盘申请' WHERE deleted=0
        AND parent_id=disk_id AND component='form/secure-disk/apply';
    IF NOT EXISTS (SELECT 1 FROM system_menu WHERE deleted=0 AND permission='form:secure-disk:issue') THEN
        INSERT INTO system_menu(id,name,permission,type,sort,parent_id,path,icon,component,component_name,status,visible,keep_alive,always_show,creator,updater,deleted)
        SELECT nextval('system_menu_seq'),'确认表单及导出操作日志','form:secure-disk:issue',3,1,id,'','','','',0,true,false,true,'1','1',0
        FROM system_menu WHERE deleted=0 AND parent_id=disk_id AND path='apply';
    END IF;
    UPDATE system_menu SET name='确认表单及导出操作日志'
    WHERE deleted=0 AND permission='form:secure-disk:issue';
END $$;

-- 按租户名称查找，避免写死不同环境中的租户 ID。
DO $secure_disk_sites$
DECLARE
    shanghai_tenant bigint;
    ningbo_tenant bigint;
    shanghai_count integer;
    ningbo_count integer;
    ningbo_number_prefix varchar(32) := 'SD-A';
BEGIN
    SELECT count(*), min(id) INTO shanghai_count, shanghai_tenant
    FROM system_tenant WHERE deleted=0 AND status=0 AND btrim(name)='上海';
    SELECT count(*), min(id) INTO ningbo_count, ningbo_tenant
    FROM system_tenant WHERE deleted=0 AND status=0 AND btrim(name)='宁波';
    IF shanghai_count <> 1 OR ningbo_count <> 1 THEN
        RAISE EXCEPTION '需要各有一个启用的上海和宁波租户，请先核对 system_tenant';
    END IF;
    INSERT INTO form_secure_site(tenant_id, site, number_prefix)
    VALUES (shanghai_tenant,'SHANGHAI','SD-A'),(ningbo_tenant,'NINGBO',ningbo_number_prefix)
    ON CONFLICT (tenant_id) DO NOTHING;
    IF NOT EXISTS (SELECT 1 FROM form_secure_site WHERE tenant_id=shanghai_tenant AND site='SHANGHAI' AND number_prefix='SD-A')
        OR NOT EXISTS (SELECT 1 FROM form_secure_site WHERE tenant_id=ningbo_tenant AND site='NINGBO' AND number_prefix=ningbo_number_prefix) THEN
        RAISE EXCEPTION '已有安全盘站点绑定与计划不一致，请核对';
    END IF;
END
$secure_disk_sites$;

-- 多租户先配置站点绑定。本脚本只导入上海租户，单租户保留内部数据标识 1。
SET LOCAL standard_conforming_strings=on;
INSERT INTO form_secure_rule(tenant_id,category,instrument,path,permissions,enabled,path_editable)
SELECT target.tenant_id, seed.*, strpos(seed.path, '......') > 0 FROM (
    SELECT tenant_id FROM form_secure_site WHERE site='SHANGHAI'
    UNION ALL SELECT 1::bigint WHERE NOT EXISTS (SELECT 1 FROM form_secure_site)
) target
CROSS JOIN (VALUES
('Study','FCM','\\192.168.30.103\Study\FACS\MD\{project}\Canto II\Raw Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','FCM','\\192.168.30.103\Study\FACS\MV\{project}\Canto II\Raw Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','FCM','\\192.168.30.103\Study\FACS\SA\{project}\Canto II\Raw Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','FCM','\\192.168.30.103\Study\FACS\PT\{project}\Canto II\Raw Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','FCM','\\192.168.30.103\Study\FACS\MD\{project}\Canto II\Analysis Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','FCM','\\192.168.30.103\Study\FACS\MV\{project}\Canto II\Analysis Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','FCM','\\192.168.30.103\Study\FACS\SA\{project}\Canto II\Analysis Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','FCM','\\192.168.30.103\Study\FACS\PT\{project}\Canto II\Analysis Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','CytoFLEX','\\192.168.30.103\Study\FACS\MD\{project}\CytoFLEX\Export Data','["R1","R2","R3","R4","R5","W1","W2","W3","W6"]'::jsonb,true),
('Study','CytoFLEX','\\192.168.30.103\Study\FACS\MV\{project}\CytoFLEX\Export Data','["R1","R2","R3","R4","R5","W1","W2","W3","W6"]'::jsonb,true),
('Study','CytoFLEX','\\192.168.30.103\Study\FACS\SA\{project}\CytoFLEX\Export Data','["R1","R2","R3","R4","R5","W1","W2","W3","W6"]'::jsonb,true),
('Study','CytoFLEX','\\192.168.30.103\Study\FACS\PT\{project}\CytoFLEX\Export Data','["R1","R2","R3","R4","R5","W1","W2","W3","W6"]'::jsonb,true),
('Study','CytoFLEX','\\192.168.30.103\Study\FACS\MD\{project}\CytoFLEX\Analysis Data','["R1","R2","R3","R4","R5","W1","W2","W3","W6"]'::jsonb,true),
('Study','CytoFLEX','\\192.168.30.103\Study\FACS\MV\{project}\CytoFLEX\Analysis Data','["R1","R2","R3","R4","R5","W1","W2","W3","W6"]'::jsonb,true),
('Study','CytoFLEX','\\192.168.30.103\Study\FACS\SA\{project}\CytoFLEX\Analysis Data','["R1","R2","R3","R4","R5","W1","W2","W3","W6"]'::jsonb,true),
('Study','CytoFLEX','\\192.168.30.103\Study\FACS\PT\{project}\CytoFLEX\Analysis Data','["R1","R2","R3","R4","R5","W1","W2","W3","W6"]'::jsonb,true),
('Study','Flowjo(wsp,excel,pdf)','\\192.168.30.103\Study\FACS\MD\{project}\Flowjo\Analysis Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','Flowjo(wsp,excel,pdf)','\\192.168.30.103\Study\FACS\MV\{project}\Flowjo\Analysis Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','Flowjo(wsp,excel,pdf)','\\192.168.30.103\Study\FACS\SA\{project}\Flowjo\Analysis Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','Flowjo(wsp,excel,pdf)','\\192.168.30.103\Study\FACS\PT\{project}\Flowjo\Analysis Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','Flowjo(fcs)','\\192.168.30.103\Study\FACS\MD\{project}\Flowjo\FCS','["R1","R2","R3","R4","R5","W1","W2","W4"]'::jsonb,true),
('Study','Flowjo(fcs)','\\192.168.30.103\Study\FACS\MV\{project}\Flowjo\FCS','["R1","R2","R3","R4","R5","W1","W2","W4"]'::jsonb,true),
('Study','Flowjo(fcs)','\\192.168.30.103\Study\FACS\SA\{project}\Flowjo\FCS','["R1","R2","R3","R4","R5","W1","W2","W4"]'::jsonb,true),
('Study','Flowjo(fcs)','\\192.168.30.103\Study\FACS\PT\{project}\Flowjo\FCS','["R1","R2","R3","R4","R5","W1","W2","W4"]'::jsonb,true),
('Study','DESS','\\192.168.30.103\Study\FACS\MD\{project}\DESS','["R1","R2","R3","R4","R5","W1","W2","W3","W4"]'::jsonb,true),
('Study','DESS','\\192.168.30.103\Study\FACS\MV\{project}\DESS','["R1","R2","R3","R4","R5","W1","W2","W3","W4"]'::jsonb,true),
('Study','DESS','\\192.168.30.103\Study\FACS\SA\{project}\DESS','["R1","R2","R3","R4","R5","W1","W2","W3","W4"]'::jsonb,true),
('Study','DESS','\\192.168.30.103\Study\FACS\PT\{project}\DESS','["R1","R2","R3","R4","R5","W1","W2","W3","W4"]'::jsonb,true),
('Study','Cytek(zip)','\\192.168.30.103\Study\FACS\MD\{project}\Cytek\Raw Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','Cytek(zip)','\\192.168.30.103\Study\FACS\MV\{project}\Cytek\Raw Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','Cytek(zip)','\\192.168.30.103\Study\FACS\SA\{project}\Cytek\Raw Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','Cytek(zip)','\\192.168.30.103\Study\FACS\PT\{project}\Cytek\Raw Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Study','Cytek(pdf,csv)','\\192.168.30.103\Study\FACS\MD\{project}\Cytek\Analysis Data','["R1","R2","R3","R4","R5","W1","W2","W5"]'::jsonb,true),
('Study','Cytek(pdf,csv)','\\192.168.30.103\Study\FACS\MV\{project}\Cytek\Analysis Data','["R1","R2","R3","R4","R5","W1","W2","W5"]'::jsonb,true),
('Study','Cytek(pdf,csv)','\\192.168.30.103\Study\FACS\SA\{project}\Cytek\Analysis Data','["R1","R2","R3","R4","R5","W1","W2","W5"]'::jsonb,true),
('Study','Cytek(pdf,csv)','\\192.168.30.103\Study\FACS\PT\{project}\Cytek\Analysis Data','["R1","R2","R3","R4","R5","W1","W2","W5"]'::jsonb,true),
('Study','DPCR','\\192.168.30.103\Study\Non-FACS\{project}\DPCR','["R1","R2","R3","R4","R5","W1","W2","W4"]'::jsonb,true),
('Study','EMR','\\192.168.30.103\Study\Non-FACS\{project}\EMR','["R1","R2","R3","R4","R5","W1","W3","W4"]'::jsonb,true),
('Study','LUM','\\192.168.30.103\Study\Non-FACS\{project}\Luminex','["R1","R2","R3","R4","R5","W1","W3","W6"]'::jsonb,true),
('Study','MSD-001','\\192.168.30.103\Study\Non-FACS\{project}\MSD-001','["R1","R2","R3","R4","R5","W1","W2","W3","W4"]'::jsonb,true),
('Study','MSD-002','\\192.168.30.103\Study\Non-FACS\{project}\MSD-002','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','QPCR','\\192.168.30.103\Study\Non-FACS\{project}\QPCR','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','QPCR','\\192.168.30.103\Study\IHC\MD\{project}\QPCR','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','QPCR','\\192.168.30.103\Study\IHC\MV\{project}\QPCR','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','QPCR','\\192.168.30.103\Study\IHC\SA\{project}\QPCR','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','QPCR','\\192.168.30.103\Study\NGS\MD\{project}\QPCR','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','QPCR','\\192.168.30.103\Study\NGS\MV\{project}\QPCR','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','QPCR','\\192.168.30.103\Study\NGS\SA\{project}\QPCR','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','INF','\\192.168.30.103\Study\Non-FACS\{project}\Tecan','["R1","R2","R3","R4","R5","W1","W6"]'::jsonb,true),
('Study','EMR','\\192.168.30.103\Study\Non-FACS\PT\{project}\EMR','["R1","R2","R3","R4","R5","W1","W3","W4"]'::jsonb,true),
('Study','QPCR','\\192.168.30.103\Study\Non-FACS\PT\{project}\QPCR','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','SIM','\\192.168.30.103\Study\Non-FACS\{project}\SIM','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','SAS','\\192.168.30.103\Study\Statistical Analysis\{project}\CP','["R1","R2","R3","R4","R5","W1","W2","W6"]'::jsonb,true),
('Study','SAS','\\192.168.30.103\Study\Statistical Analysis\{project}\Outlier','["R1","R2","R3","R4","R5","W1","W2","W6"]'::jsonb,true),
('Study','SAS','\\192.168.30.103\Study\Statistical Analysis\{project}\Cpcheck','["R1","R2","R3","R4","R5","W1","W2","W6"]'::jsonb,true),
('Study','SAS','\\192.168.30.103\Study\Ningbo-Statistical Analysis\{project}\CP','["R1","R2","R3","R4","R5","W1","W2","W6"]'::jsonb,true),
('Study','SAS','\\192.168.30.103\Study\Ningbo-Statistical Analysis\{project}\Outlier','["R1","R2","R3","R4","R5","W1","W2","W6"]'::jsonb,true),
('Study','SAS','\\192.168.30.103\Study\Ningbo-Statistical Analysis\{project}\Cpcheck','["R1","R2","R3","R4","R5","W1","W2","W6"]'::jsonb,true),
('Study','SAS','\\192.168.30.103\Study\PK Statistical Project\{project}','["R1","R2","R3","R4","R5","W1","W2","W6"]'::jsonb,true),
('Study','AID-001','\\192.168.30.103\Study\Non-FACS\{project}\AID-001','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','ESP-001','\\192.168.30.103\Study\Non-FACS\{project}\ESP-001','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Study','SCA-001','\\192.168.30.103\Study\IHC\MD\{project}\SCA-001','["R1","R2","R3","R4","R5","W1","W2","W4"]'::jsonb,true),
('Study','SCA-001','\\192.168.30.103\Study\IHC\MV\{project}\SCA-001','["R1","R2","R3","R4","R5","W1","W2","W4"]'::jsonb,true),
('Study','SCA-001','\\192.168.30.103\Study\IHC\SA\{project}\SCA-001','["R1","R2","R3","R4","R5","W1","W2","W4"]'::jsonb,true),
('Study','SCA-001','\\192.168.30.103\Study\NGS\MD\{project}\SCA-001','["R1","R2","R3","R4","R5","W1","W2","W4"]'::jsonb,true),
('Study','SCA-001','\\192.168.30.103\Study\NGS\MV\{project}\SCA-001','["R1","R2","R3","R4","R5","W1","W2","W4"]'::jsonb,true),
('Study','SCA-001','\\192.168.30.103\Study\NGS\SA\{project}\SCA-001','["R1","R2","R3","R4","R5","W1","W2","W4"]'::jsonb,true),
('Training','FCM','\\192.168.30.103\Training\Technical Training\FACS','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Training','CytoFLEX','\\192.168.30.103\Training\Technical Training\Cyto FLEX','["R1","R2","R3","R4","R5","W1","W2","W3","W6"]'::jsonb,true),
('Training','Cytek(zip)','\\192.168.30.103\Training\Technical Training\Cytek\Raw Data','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Training','Cytek(pdf,csv)','\\192.168.30.103\Training\Technical Training\Cytek\Analysis Data','["R1","R2","R3","R4","R5","W1","W2","W5"]'::jsonb,true),
('Training','EMR','\\192.168.30.103\Training\Technical Training\EMR','["R1","R2","R3","R4","R5","W1","W3","W4"]'::jsonb,true),
('Training','MSD-001','\\192.168.30.103\Training\Technical Training\MSD-001','["R1","R2","R3","R4","R5","W1","W2","W3","W4"]'::jsonb,true),
('Training','MSD-002','\\192.168.30.103\Training\Technical Training\MSD-002','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Training','QPCR','\\192.168.30.103\Training\Technical Training\PCR','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('Training','INF','\\192.168.30.103\Training\Technical Training\Tecan','["R1","R2","R3","R4","R5","W1","W6"]'::jsonb,true),
('MSD Daily Check','MSD-001','\\192.168.30.103\MSD Daily Check\MSD-001','["R1","R2","R3","R4","R5","W1","W2","W3","W4"]'::jsonb,true),
('MSD Daily Check','MSD-002','\\192.168.30.103\MSD Daily Check\MSD-002','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('EMR Daily Check','EMR','\\192.168.30.103\EMR Daily Check\EMR-001','["R1","R2","R3","R4","R5","W1","W3","W4"]'::jsonb,true),
('EMR Daily Check','EMR','\\192.168.30.103\EMR Daily Check\EMR-002','["R1","R2","R3","R4","R5","W1","W3","W4"]'::jsonb,true),
('EMR Daily Check','EMR','\\192.168.30.103\EMR Daily Check\EMR-003','["R1","R2","R3","R4","R5","W1","W3","W4"]'::jsonb,true),
('EMR Daily Check','EMR','\\192.168.30.103\EMR Daily Check\EMR-005','["R1","R2","R3","R4","R5","W1","W3","W4"]'::jsonb,true),
('EMR Daily Check','read only','\\192.168.30.103\EMR Daily Check\daily cheak protocol','["R1","R2","R3","R4","R5"]'::jsonb,true),
('GXPadmin','read only','\\192.168.30.103\GXPadmin\edb for file linking','["R1","R2","R3","R4","R5"]'::jsonb,true),
('CP','Winnonlin','\\192.168.30.103\CP\{project}\Raw data','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('CP','Winnonlin','\\192.168.30.103\CP\{project}\WNL','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('CP','Winnonlin','\\192.168.30.103\CP\{project}\EDC database','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('CP','Winnonlin-002','\\192.168.30.103\CP\{project}\Raw data-002','["R1","R2","R3","R4","R5","W1","W5"]'::jsonb,true),
('CP','Winnonlin-002','\\192.168.30.103\CP\{project}\WNL-002','["R1","R2","R3","R4","R5","W1","W5"]'::jsonb,true),
('CP','Winnonlin-002','\\192.168.30.103\CP\{project}\EDC database-002','["R1","R2","R3","R4","R5","W1","W5"]'::jsonb,true),
('文件上传','file upload','\\192.168.30.103\......\{project}\file upload','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('文件夹上传','folder upload','\\192.168.30.103\......\{project}\folder upload','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true),
('Data transfer','DT','\\192.168.30.103\......\{project}\Data transfer','["R1","R2","R3","R4","R5","W1"]'::jsonb,true),
('QC','QC','\\192.168.30.103\QC','["R1","R2","R3","R4","R5","W1","W2"]'::jsonb,true)
) AS seed(category,instrument,path,permissions,enabled)
WHERE NOT EXISTS (
    SELECT 1 FROM form_secure_rule existing
    WHERE existing.tenant_id=target.tenant_id AND existing.category=seed.category
      AND existing.instrument=seed.instrument AND existing.path=seed.path
)
ON CONFLICT (tenant_id,category,instrument,path) WHERE NOT deleted DO NOTHING;

-- 两地均为新业务，流水从 1 开始；重跑保留已经初始化的年度流水。
DO $secure_disk_counters$
DECLARE
    target_year integer := EXTRACT(YEAR FROM CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Shanghai')::integer;
    ningbo_version integer := NULL;
    -- For existing offline records, enter the approved next number for each site.
    shanghai_next_from_legacy integer := 1;
    ningbo_next_from_legacy integer := 1;
BEGIN
    IF shanghai_next_from_legacy IS NULL OR shanghai_next_from_legacy < 1
        OR ningbo_next_from_legacy IS NULL OR ningbo_next_from_legacy < 1 THEN
        RAISE EXCEPTION '旧台账下一流水号必须是正整数';
    END IF;
    IF ningbo_version IS NOT NULL AND ningbo_version < 1 THEN
        RAISE EXCEPTION '宁波表单版本必须是正整数';
    END IF;
    INSERT INTO form_secure_counter(tenant_id, issue_year, next_no, version, initialized_by, source)
    SELECT site.tenant_id, target_year,
        GREATEST(CASE WHEN site.site='SHANGHAI' THEN shanghai_next_from_legacy ELSE ningbo_next_from_legacy END,
                 COALESCE((SELECT max(a.sequence_no) FROM form_secure_application a
                             WHERE a.tenant_id=site.tenant_id AND a.issue_year=target_year),0)+1),
        CASE WHEN site.site='SHANGHAI' THEN 2 ELSE ningbo_version END, 0, '安全盘部署初始化'
    FROM form_secure_site site
    WHERE site.site='SHANGHAI' OR ningbo_version IS NOT NULL
    ON CONFLICT (tenant_id, issue_year) DO NOTHING;

    IF ningbo_version IS NULL AND NOT EXISTS (
        SELECT 1 FROM form_secure_counter c JOIN form_secure_site s USING (tenant_id)
        WHERE s.site='NINGBO' AND c.issue_year=target_year
    ) THEN
        RAISE NOTICE '宁波年度流水尚未初始化，请填写正式模板的 ningbo_version 后重跑本脚本';
    END IF;
END
$secure_disk_counters$;

SELECT s.tenant_id, s.site, s.number_prefix,
       (SELECT count(*) FROM form_secure_rule r WHERE r.tenant_id=s.tenant_id AND NOT r.deleted) AS rule_count,
       c.issue_year, c.next_no, c.version
FROM form_secure_site s
LEFT JOIN form_secure_counter c ON c.tenant_id=s.tenant_id
    AND c.issue_year=EXTRACT(YEAR FROM CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Shanghai')::integer
ORDER BY s.site;

COMMIT;
