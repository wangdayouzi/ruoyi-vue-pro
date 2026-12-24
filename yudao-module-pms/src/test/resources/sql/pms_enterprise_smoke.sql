-- PostgreSQL only. Run against an isolated empty test schema after initialization.
-- No worker or notification service should be connected. All rows are rolled back.
BEGIN;
DO $$
DECLARE
    pid bigint;
    tid bigint;
    state_name text;
    rev bigint;
    n int;
BEGIN
    INSERT INTO pms_project(name,type,level,tenant_id)
        VALUES ('PMS smoke',1,1,900001) RETURNING id,project_state INTO pid,state_name;
    IF state_name IS DISTINCT FROM 'ACTIVE' THEN RAISE EXCEPTION 'project state'; END IF;
    INSERT INTO pms_work_item(project_id,type,serial_number,name,priority,status_id,status,tenant_id)
        VALUES(pid,3,1,'deliver',2,1,1,900001) RETURNING id,revision INTO tid,rev;
    IF rev IS DISTINCT FROM 0 THEN RAISE EXCEPTION 'revision default'; END IF;
    INSERT INTO pms_project_file(tenant_id,project_id,item_id,folder,name,version,payload,uploader)
        VALUES(900001,pid,tid,'test','report.txt',1,decode('616263','hex'),11);
    BEGIN
        INSERT INTO pms_project_file(tenant_id,project_id,item_id,folder,name,version,payload,uploader)
            VALUES(900001,pid,tid,'test','report.txt',1,decode('64','hex'),11);
        RAISE EXCEPTION 'duplicate file version accepted';
    EXCEPTION WHEN unique_violation THEN NULL;
    END;
    INSERT INTO pms_delivery(tenant_id,project_id,item_id,recipient,kind,channel,dedup_key)
        SELECT 900001,pid,tid,11,'assign',ch,'smoke.'||tid
        FROM unnest(ARRAY['mail','mail','ding','ding']) ch ON CONFLICT DO NOTHING;
    SELECT count(*) INTO n FROM pms_delivery WHERE tenant_id=900001 AND project_id=pid AND state='PENDING';
    IF n <> 2 THEN RAISE EXCEPTION 'channel deduplication'; END IF;
END $$;
ROLLBACK;
