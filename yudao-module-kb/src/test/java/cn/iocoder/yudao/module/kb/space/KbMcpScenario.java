package cn.iocoder.yudao.module.kb.space;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.content.KbDocumentService;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.DocumentType;
import cn.iocoder.yudao.module.kb.search.KbSearchService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 在本地模拟按用户列目录、找文件、全文查询和打开原文。无需 MCP 服务和外部模型。 */
record KbMcpScenario(JdbcTemplate jdbc, TransactionTemplate tx, KbIdentityService identity,
                     KbDocumentService documents, KbSearchService search) {

    private record Case(String question, String terms, Set<Integer> users, Map<Long, String> evidence) {
    }

    void run(long[] spaces, long[] parents, long hidden, Runnable rebuild, Runnable revoke) {
        long card = add(spaces[0], parents[0], "临时门禁卡办理办法", "门禁卡遗失后，临时门禁卡请向南楼服务台申请。");
        long room = add(spaces[0], parents[0], "会议室预约操作手册", "会议室预约后需要取消，请在协作平台的我的预订中操作。");
        long travel = add(spaces[0], parents[0], "差旅报销办理流程", "差旅报销每月十五日截止。");
        revise(travel, 1, "差旅报销每月二十日截止，逾期顺延。", true);
        revise(travel, 2, "差旅报销每月二十五日截止，未公开白桦草案。", false);
        long wifi = add(spaces[1], parents[1], "访客无线网络接入", "访客无线网络的临时账号由信息中心前台发放。");
        long project = add(spaces[1], hidden, "青鹭项目移交清单", "青鹭项目的移交负责人是演示角色甲，归档标记为蓝屿七号。");
        long device = add(spaces[2], parents[2], "投影仪借用登记", "借用投影仪需要去设备台账登记。");
        long archive = add(spaces[4], parents[4], "雁栖项目归档说明", "雁栖项目归档由资料组乙接收。");
        long desk = add(spaces[12], parents[12], "办公资源使用指南",
                "本手册供新员工查阅。".repeat(85) + "宁波工位预订入口在员工门户的办公服务页。");
        long process = add(spaces[0], parents[0], "跨城住宿申请流程", "住宿费限额见《ZX-BX-017》。");
        long standard = add(spaces[1], parents[1], "异地住宿费用标准",
                "# 住宿标准\n\n| 城市 | 上限 |\n| --- | --- |\n| 宁波 | 400 元 |\n\n例外情况需事先审批。");
        jdbc.update("UPDATE kb_document SET number=? WHERE node_id=?", "ZX-BX-017", standard);
        search.consume();
        fill(spaces, parents, hidden);
        rebuild.run();

        var all = Set.of(50, 30, 60, 40, 20);
        var three = Set.of(30, 60, 40, 20);
        // 人工编排工具调用，不把问题原句、预期文件和可见范围交给检索器。
        var questions = List.of(
                new Case("我的门禁卡丢了，去哪儿办临时卡？", "临时门禁卡", all, Map.of(card, "南楼服务台")),
                new Case("怎么取消已预约的会议室？", "会议室 取消", all, Map.of(room, "我的预订")),
                new Case("差旅报销每月几号截止？", "差旅报销", all, Map.of(travel, "二十日截止")),
                new Case("访客的无线网络账号在哪里领？", "访客无线网络", three, Map.of(wifi, "信息中心前台")),
                new Case("青鹭项目由谁负责移交？", "青鹭项目", Set.of(20), Map.of(project, "演示角色甲")),
                new Case("借投影仪要去哪里登记？", "投影仪", three, Map.of(device, "设备台账")),
                new Case("雁栖项目的归档材料交给谁？", "雁栖项目", Set.of(60, 40, 20), Map.of(archive, "资料组乙")),
                new Case("宁波的工位怎么预订？", "宁波 工位", Set.of(40, 20), Map.of(desk, "员工门户")),
                new Case("临时门禁卡和访客无线网络账号要分别找谁办理？", "临时门禁卡|访客无线网络", all,
                        Map.of(card, "南楼服务台", wifi, "信息中心前台")),
                new Case("总部的宠物托管点在哪一层？", "宠物托管", Set.of(), Map.of()));

        var times = new ArrayList<Long>();
        int complete = 0, partial = 0, empty = 0;
        for (int user : List.of(50, 30, 60, 40, 20)) {
            var tools = new Tools(user);
            for (var test : questions) {
                var expected = new HashSet<Long>();
                if (test.users.contains(user)) expected.addAll(test.evidence.keySet());
                if (user == 50) expected.remove(wifi);
                long start = System.nanoTime();
                var observed = new HashSet<Long>();
                for (String term : test.terms.split("\\|")) {
                    var hits = tools.find(term);
                    if (hits.isEmpty()) hits = tools.grep(term);
                    for (var hit : hits) {
                        long id = hit.id();
                        assertTrue(expected.contains(id), user + " " + test.question + " " + hit.title());
                        assertTrue(observed.add(id));
                        var doc = tools.open(hit).orElseThrow();
                        assertEquals(id == travel ? 2 : 1, doc.versionNo());
                        assertTrue(doc.body().contains(test.evidence.get(id)));
                        if (id == desk) assertTrue(doc.body().startsWith("公司资料。本手册") && doc.body().length() > 800);
                    }
                }
                times.add(System.nanoTime() - start);
                assertEquals(expected, observed, user + " " + test.question);
                if (expected.isEmpty()) empty++;
                else if (expected.size() < test.evidence.size()) partial++;
                else complete++;
            }
        }
        times.sort(Long::compareTo);
        System.out.printf(Locale.ROOT, "KB_SIM n=%d complete=%d partial=%d empty=%d p50=%.1fms p95=%.1fms%n",
                times.size(), complete, partial, empty, times.get(24) / 1e6, times.get(47) / 1e6);

        // 根据实际读出的引用编号决定下一次查询，不能用流程里的提示替代标准原文。
        var reader = new Tools(20);
        var limited = new Tools(50);
        for (var tools : List.of(reader, limited)) {
            var main = tools.open(tools.find("跨城住宿申请").get(0)).orElseThrow();
            assertEquals(process, main.node().id());
            var reference = Pattern.compile("《([^》]+)》").matcher(main.body());
            assertTrue(reference.find());
            var linked = tools.byNumber(reference.group(1));
            if (tools == limited) {
                assertTrue(linked.isEmpty());
            } else {
                assertEquals(1, linked.size());
                var rule = tools.open(linked.get(0)).orElseThrow();
                assertEquals(standard, rule.node().id());
                assertTrue(rule.body().contains("| 宁波 | 400 元 |"));
                assertTrue(rule.body().contains("例外情况需事先审批"));
            }
        }
        assertTrue(reader.ls(spaces[1], parents[1]).contains(hidden));
        assertFalse(new Tools(40).ls(spaces[1], parents[1]).contains(hidden));
        var restricted = reader.find("青鹭项目").get(0);
        assertTrue(new Tools(40).open(restricted).isEmpty());
        revoke.run();
        assertTrue(reader.open(restricted).isEmpty());
        assertTrue(reader.find("青鹭项目").isEmpty());
        assertTrue(reader.grep("蓝屿七号").isEmpty());
        var old = reader.find("差旅报销").get(0);
        revise(travel, 2, "新报销办法另行通知。", true);
        assertTrue(reader.open(old).isEmpty());
        assertTrue(reader.grep("二十日截止").isEmpty());
        assertEquals(3, reader.open(reader.find("差旅报销").get(0)).orElseThrow().versionNo());
    }

    /** 仅用于模拟的只读工具。登录账号由调用会话绑定，工具参数无权指定身份。 */
    private final class Tools {
        private final int user;

        private Tools(int user) {
            this.user = user;
        }

        List<Long> ls(long space, long parent) {
            List<Long> ids = new ArrayList<>();
            Long after = 0L;
            do {
                var page = search.children(identity.resolve(user), space, parent, after, 100);
                page.list().forEach(child -> ids.add(child.id()));
                after = page.nextAfterId();
            } while (after != null);
            return ids;
        }

        List<KbSearchService.Result> find(String keyword) {
            return search.top(identity.resolve(user), query(keyword), true);
        }

        List<KbSearchService.Result> byNumber(String number) {
            var query = new KbSearchService.Query(null, null, null, null, null, null, 1, 5,
                    null, null, null, null, null, null, number);
            return search.top(identity.resolve(user), query, true);
        }

        List<KbSearchService.Result> grep(String keyword) {
            return search.top(identity.resolve(user), query(keyword));
        }

        private KbSearchService.Query query(String keyword) {
            return new KbSearchService.Query(null, keyword, null, null, null, null, 1, 5);
        }

        Optional<KbDocumentService.DocumentView> open(KbSearchService.Result reference) {
            try {
                return Optional.of(documents.published(identity.resolve(user), reference.spaceId(),
                        reference.id(), reference.versionNo()));
            } catch (ServiceException denied) {
                if (NOT_FOUND.getCode().equals(denied.getCode()) || FORBIDDEN.getCode().equals(denied.getCode())) {
                    return Optional.empty();
                }
                throw denied;
            }
        }
    }

    private long add(long space, long parent, String title, String body) {
        var author = identity.resolve(10);
        return tx.execute(s -> documents.create(author, new KbDocumentService.Create(space, parent, title,
                UUID.randomUUID(), DocumentType.RICH_TEXT, "公司资料。" + body, null, true)));
    }

    private void revise(long id, long current, String body, boolean publish) {
        var author = identity.resolve(10);
        var draft = documents.draft(author, id);
        tx.executeWithoutResult(s -> documents.update(author, id, new KbDocumentService.Update(current,
                "差旅报销办理流程", "公司资料。" + body, null, publish, draft.revision(), null)));
    }

    private void fill(long[] spaces, long[] parents, long hidden) {
        for (int i = 0; i < spaces.length; i++) {
            int already = jdbc.queryForObject("SELECT count(*) FROM kb_document WHERE space_id=?", Integer.class, spaces[i]);
            jdbc.update("""
                INSERT INTO kb_node(space_id,parent_id,node_type,title,created_by,request_id,draft)
                SELECT ?,case when i<=? then ? else ? end,'DOCUMENT',
                    case when i%17=0 then '会议室预约月报' when i%11=0 then '项目交接记录' else '行政记录' end || i,10,gen_random_uuid(),false
                FROM generate_series(1,?) i
                """, spaces[i], i == 1 ? 199 : 0, hidden, parents[i], 400 - already);
        }
        jdbc.execute("""
              INSERT INTO kb_document(node_id,space_id,document_type,version_no,published_at)
              SELECT id,space_id,'RICH_TEXT',1,now() FROM kb_node WHERE node_type='DOCUMENT'
              AND NOT EXISTS(SELECT 1 FROM kb_document d WHERE d.node_id=kb_node.id)
              """);
        jdbc.execute("""
              INSERT INTO kb_document_version(node_id,version_no,title,body,editor_id)
              SELECT n.id,1,n.title,'公司资料。'||case when n.title like '会议室%' then '会议室预约次数和部门利用率统计。'
                else '中心日常办公台账。' end|| repeat('文件移交后由指定同事负责登记和保管。',42),10
              FROM kb_node n WHERE n.node_type='DOCUMENT'
              AND NOT EXISTS(SELECT 1 FROM kb_document_version v WHERE v.node_id=n.id)
              """);
        jdbc.execute("""
              INSERT INTO kb_search_entry(generation_id,node_id,space_id,event_id,version_no,searchable_text)
              SELECT a.generation_id,n.id,n.space_id,0,1,n.title||v.body
              FROM kb_search_alias a CROSS JOIN kb_node n JOIN kb_document_version v ON v.node_id=n.id
              WHERE a.name='active' AND NOT EXISTS (select 1 from kb_search_entry e where e.node_id=n.id)
              """);
        for (String table : List.of("kb_search_entry", "kb_node", "kb_document", "kb_document_version")) {
            jdbc.execute("VACUUM ANALYZE " + table);
        }
    }
}
