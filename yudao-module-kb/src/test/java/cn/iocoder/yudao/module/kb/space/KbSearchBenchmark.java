package cn.iocoder.yudao.module.kb.space;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.content.KbDocumentService;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbSearchMapper;
import cn.iocoder.yudao.module.kb.search.KbSearchIndex;
import cn.iocoder.yudao.module.kb.search.KbSearchService;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** 仅由隔离的 PostgreSQL 用例调用，数据构建和预热不计入延迟。 */
record KbSearchBenchmark(JdbcTemplate jdbc, KbSearchMapper mapper, KbSearchIndex index,
                         KbSearchService search, KbDocumentService documents, Principal reader) {

    void run(LongSupplier createSpace, OpenSearchClient client, String alias) throws Exception {
        int libraries = Integer.getInteger("kb.spaces", 5);
        int perSpace = Integer.getInteger("kb.docs", 2000);
        int samples = Integer.getInteger("kb.samples", 20);
        int concurrency = Integer.getInteger("kb.concurrency", 5);
        if (libraries < 1 || perSpace < 1 || samples < 1 || concurrency < 1) {
            throw new IllegalArgumentException("压测参数必须为正整数");
        }
        int depth = Integer.getInteger("kb.depth", 0);
        if (depth < 0) throw new IllegalArgumentException("目录深度不能为负数");
        int total = Math.multiplyExact(libraries, perSpace);
        long first = createSpace.getAsLong();
        for (int i = 0; i < libraries; i++) {
            long space = i == 0 ? first : createSpace.getAsLong();
            Long parent = null;
            for (int level = 0; level < depth; level++) {
                parent = jdbc.queryForObject("""
                        INSERT INTO kb_node(space_id,parent_id,node_type,title,created_by)
                        VALUES (?,?,'FOLDER',?,10) RETURNING id
                        """, Long.class, space, parent, "目录" + level);
            }
            jdbc.update("""
                    INSERT INTO kb_node(space_id,parent_id,node_type,title,created_by,request_id,draft)
                    SELECT ?,?,'DOCUMENT','规程'||i,10,gen_random_uuid(),false FROM generate_series(1,?) i
                    """, space, parent, perSpace);
        }
        populate();
        long generation = mapper.activeGeneration();
        index.rebuild(after -> mapper.indexPage(generation, after));
        client.indices().refresh(r -> r.index(alias));
        assertEquals(total, client.count(r -> r.index(alias)).count());
        long id = jdbc.queryForObject("SELECT min(node_id) FROM kb_document", Long.class);
        System.out.printf("KB_BENCH spaces=%d docs=%d depth=%d%n", libraries, total, depth);
        measure("one-space", samples, 1, () -> check(first, "试剂", 5, perSpace));
        measure("all", samples, 1, () -> check(null, "试剂", 5, total));
        measure("all-20", samples, 1, () -> check(null, "试剂", 20, total));
        measure("read", samples, 1, () -> assertNotNull(documents.get(reader, id).body()));
        measure("rare", samples, 1, () -> check(null, "色谱柱校准", 5, total / 500));
        measure("miss", samples, 1, () -> check(null, "无匹配测定法", 5, 0));
        measure("concurrent", samples * 3, concurrency, () -> check(null, "试剂", 5, total));
        var top = new KbSearchService.Query(null, "试剂", null, null, null, null, 1, 5);
        measure("top-5", samples, 1, () -> assertEquals(Math.min(5, total), search.top(reader, top).size()));
        measure("top-5-concurrent", samples * 3, concurrency,
                () -> assertEquals(Math.min(5, total), search.top(reader, top).size()));
        check(null, "试剂 保存", 5, total);
        int last = (total - 1) / 100 + 1;
        var tail = search.search(reader, new KbSearchService.Query(null, "试剂 保存", null, null, null, null, last, 100));
        assertEquals(total - (last - 1) * 100, tail.getList().size());
        assertEquals(id, tail.getList().get(tail.getList().size() - 1).id());
    }

    private void populate() {
        jdbc.execute("""
                INSERT INTO kb_document(node_id,space_id,document_type,version_no,published_at)
                SELECT id,space_id,'RICH_TEXT',1,now() FROM kb_node WHERE node_type='DOCUMENT'
                """);
        jdbc.execute("""
                INSERT INTO kb_document_version(node_id,version_no,title,body,editor_id)
                SELECT id,1,title,'试剂管理'||repeat('样品入库后应按照规定的温度保存。',120)
                    ||CASE WHEN row_number() OVER (ORDER BY id)%500=0 THEN '色谱柱校准' ELSE '' END,10
                FROM kb_node WHERE node_type='DOCUMENT'
                """);
        jdbc.execute("""
                INSERT INTO kb_search_entry(generation_id,node_id,space_id,event_id,version_no,searchable_text)
                SELECT a.generation_id,n.id,n.space_id,0,1,n.title||v.body
                FROM kb_search_alias a CROSS JOIN kb_node n JOIN kb_document_version v ON v.node_id=n.id
                WHERE a.name='active'
                """);
        for (String table : List.of("kb_search_entry", "kb_node", "kb_document", "kb_document_version")) {
            jdbc.execute("VACUUM ANALYZE " + table);
        }
    }

    private void check(Long spaceId, String keyword, int size, int expected) {
        var query = new KbSearchService.Query(spaceId, keyword, null, null, null, null, 1, size);
        var result = search.search(reader, query);
        assertEquals((long) expected, result.getTotal());
        assertEquals(Math.min(size, expected), result.getList().size());
    }

    private static void measure(String scenario, int count, int threads, Runnable action) throws Exception {
        for (int i = 0; i < 3; i++) action.run();
        Callable<Long> timed = () -> {
            long start = System.nanoTime();
            action.run();
            return System.nanoTime() - start;
        };
        var pool = Executors.newFixedThreadPool(threads);
        try {
            var results = pool.invokeAll(Collections.nCopies(count, timed));
            long[] times = new long[count];
            for (int i = 0; i < count; i++) times[i] = results.get(i).get();
            Arrays.sort(times);
            System.out.printf(Locale.ROOT, "KB_BENCH %s threads=%d n=%d p50=%.1fms p95=%.1fms%n",
                    scenario, threads, count, times[count / 2] / 1e6, times[(int) Math.ceil(.95 * count) - 1] / 1e6);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(30, TimeUnit.SECONDS);
        }
    }
}
