package cn.iocoder.yudao.module.kb.space;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.infra.api.number.NumberRuleApi;
import cn.iocoder.yudao.module.infra.dal.mysql.number.NumberRuleMapper;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbAuditMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbLabelMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbSpaceGroupMapper;
import cn.iocoder.yudao.module.kb.operation.KbAuditService;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;

import cn.iocoder.yudao.module.kb.attribute.KbAttributeService;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.SubjectType;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Visibility;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.framework.KbLegacyCutoverFilter;
import cn.iocoder.yudao.module.kb.review.KbReviewService;
import cn.iocoder.yudao.module.kb.review.KbReviewNotificationGuard;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import cn.iocoder.yudao.module.kb.search.KbSearchService;
import cn.iocoder.yudao.module.kb.search.KbSearchSettings;
import cn.iocoder.yudao.module.kb.search.KbSearchIndex;
import cn.iocoder.yudao.module.kb.content.KbDocumentService;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore;
import cn.iocoder.yudao.module.kb.content.KbPrivateFiles;
import cn.iocoder.yudao.module.kb.content.KbOfficePreview;
import cn.iocoder.yudao.module.kb.content.KbVideoPlayback;
import cn.iocoder.yudao.module.kb.content.KbVideoUploads;
import cn.iocoder.yudao.module.kb.controller.admin.content.KbDocumentController;
import com.fasterxml.jackson.databind.ObjectMapper;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbPermissionPreview;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbPermissionMapper;
import cn.iocoder.yudao.module.kb.node.KbNodeStore;
import cn.iocoder.yudao.module.kb.operation.KbShareService;
import cn.iocoder.yudao.module.kb.operation.KbRecycleService;
import cn.iocoder.yudao.module.kb.operation.KbArchiveService;
import cn.iocoder.yudao.module.kb.interaction.KbInteractionService;
import cn.iocoder.yudao.module.kb.interaction.KbPersonalService;
import cn.iocoder.yudao.module.kb.interaction.KbPersonalStore;
import cn.iocoder.yudao.framework.web.config.WebProperties;
import cn.iocoder.yudao.framework.web.config.YudaoWebAutoConfiguration;
import cn.iocoder.yudao.module.kb.controller.admin.operation.KbShareController;
import cn.iocoder.yudao.module.kb.controller.admin.search.KbSearchController;
import cn.iocoder.yudao.module.kb.controller.admin.space.KbSpaceController;
import cn.iocoder.yudao.module.kb.controller.admin.space.KbSpaceGroupController;
import cn.iocoder.yudao.module.kb.controller.admin.org.KbSubjectController;
import cn.iocoder.yudao.module.kb.org.KbSubjectService;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.module.system.api.permission.PermissionApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.dingtalk.DingTalkNotificationQueue;
import cn.iocoder.yudao.module.system.api.dingtalk.dto.DingTalkMessageSendReqDTO;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbAttributeMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbDocumentMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbSpaceMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbInteractionMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbPersonalMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbNodeMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbRecycleMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbShareMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbSubjectMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbReviewMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbSearchMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbTemplateMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisXMLMapperBuilder;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.MultiDataPermissionHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.DataPermissionInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import cn.iocoder.yudao.framework.opensearch.config.YudaoOpenSearchAutoConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.time.Duration;
import java.nio.file.Files;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.function.UnaryOperator;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.HashSet;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** Covers the actual PostgreSQL schema and service queries within an isolated test schema. */
@EnabledIfEnvironmentVariable(named = "KB_TEST_PG_URL", matches = "jdbc:postgresql://(?:localhost|127\\.0\\.0\\.1):.*")
class KbSpacePostgresTest {

    private SqlSessionTemplate sessionTemplate;
    private JdbcTemplate bootstrap;
    private HikariDataSource pool;
    private JdbcTemplate jdbc;
    private String schema;
    private KbIdentityService identity;
    private KbSpaceService service;
    private KbNodeService nodes;
    private KbDocumentService documents;
    private KbDocumentStore documentStore;
    private NumberRuleApi numberRules;
    private KbAttributeService attributes;
    private KbReviewService reviews;
    private AdminUserApi reviewUsers;
    private DingTalkNotificationQueue reviewNotifications;
    private KbSearchService search;
    private final KbSearchSettings searchSettings = new KbSearchSettings();
    private KbShareService shares;
    private KbRecycleService recycle;
    private KbArchiveService archives;
    private KbInteractionService interactions;
    @TempDir
    Path privateFiles;
    private TransactionTemplate tx;
    private long group;
    private long shanghai;
    private long ningbo;

    @BeforeEach
    void initializeIsolatedSchema() throws Exception {
        String url = System.getenv("KB_TEST_PG_URL");
        String user = System.getenv("KB_TEST_PG_USER");
        String password = System.getenv("KB_TEST_PG_PASSWORD");
        bootstrap = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "kb_m1_test_" + UUID.randomUUID().toString().replace("-", "");
        bootstrap.execute("CREATE SCHEMA " + schema);
        pool = new HikariDataSource();
        pool.setJdbcUrl(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema);
        pool.setUsername(user);
        pool.setPassword(password);
        pool.setMinimumIdle(1);
        pool.setMaximumPoolSize(10);
        var dataSource = pool;
        jdbc = new JdbcTemplate(dataSource);
        var configuration = new MybatisConfiguration(new Environment("kb", new SpringManagedTransactionFactory(), dataSource));
        var plugins = new MybatisPlusInterceptor();
        plugins.addInnerInterceptor(new TenantLineInnerInterceptor(() -> new net.sf.jsqlparser.expression.LongValue(123)));
        plugins.addInnerInterceptor(new DataPermissionInterceptor((MultiDataPermissionHandler) (table, where, statement) -> null));
        configuration.addInterceptor(plugins);
        configuration.addMapper(KbLabelMapper.class);
        configuration.addMapper(KbSpaceGroupMapper.class);
        configuration.addMapper(KbAuditMapper.class);
        for (var resource : new org.springframework.core.io.support.PathMatchingResourcePatternResolver()
                .getResources("classpath*:mapper/kb/*.xml")) {
            try (var input = resource.getInputStream()) {
                new MybatisXMLMapperBuilder(input, configuration, resource.toString(), configuration.getSqlFragments()).parse();
            }
        }
        sessionTemplate = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(configuration));
        jdbc.execute("CREATE TABLE system_users(id bigint PRIMARY KEY,username text,nickname text,status smallint,deleted smallint,tenant_id bigint)");
        String migration = Files.readString(Path.of("../sql/postgresql/增量/2026-11-30-kb-m1.sql"));
        jdbc.execute(migration);
        jdbc.execute(migration);
        jdbc.execute(Files.readString(Path.of("../sql/postgresql/增量/2026-12-03-kb-space-recycle.sql")));
        var nodeSql = Files.readString(Path.of("../sql/postgresql/增量/2026-11-30-kb-m2.sql"));
        jdbc.execute(nodeSql);
        jdbc.execute(nodeSql);
        var sortSql = Files.readString(Path.of("../sql/postgresql/增量/2026-12-08-kb-node-sort.sql"));
        jdbc.execute(sortSql);
        jdbc.execute(sortSql);
        var documentSql = Files.readString(Path.of("../sql/postgresql/增量/2026-11-30-kb-m3.sql"));
        jdbc.execute(documentSql);
        jdbc.execute(documentSql);
        var draftSql = Files.readString(Path.of("../sql/postgresql/增量/2026-12-09-kb-document-draft.sql"));
        jdbc.execute(draftSql);
        jdbc.execute(draftSql);
        jdbc.execute("""
                CREATE TABLE infra_number_rule(id bigint PRIMARY KEY, tenant_id bigint, name text, code text,
                    status smallint, deleted smallint, built_in boolean)
                """);
        var sharedNumberSql = Files.readString(Path.of("../sql/postgresql/增量/2026-12-04-kb-shared-number-rule.sql"));
        jdbc.execute(sharedNumberSql);
        jdbc.execute(sharedNumberSql);
        var metadataSql = Files.readString(Path.of("../sql/postgresql/增量/2026-11-30-kb-m4.sql"));
        var operationsSql = Files.readString(Path.of("../sql/postgresql/增量/2026-11-30-kb-m5.sql"));
        jdbc.execute(metadataSql);
        jdbc.execute(metadataSql);
        // The release script also upgrades the real tenant directory. Apply just its label schema change here.
        var textIndex = Files.readString(Path.of("../sql/postgresql/增量/2026-12-24-kb-search-trgm.sql"));
        jdbc.execute(textIndex);
        jdbc.execute(textIndex);
        var labelColorSql = Files.readAllLines(Path.of("../sql/postgresql/增量/2026-12-02-kb-release.sql")).stream()
                .filter(line -> line.startsWith("ALTER TABLE kb_label ADD COLUMN IF NOT EXISTS color"))
                .findFirst().orElseThrow();
        jdbc.execute(labelColorSql);
        jdbc.execute(labelColorSql);
        jdbc.execute(operationsSql);
        jdbc.execute(operationsSql);
        var personalSql = Files.readString(Path.of("../sql/postgresql/增量/2026-12-01-kb-workspace-personal.sql"));
        jdbc.execute(personalSql);
        jdbc.execute(personalSql);
        var templateSql = Files.readString(Path.of("../sql/postgresql/增量/2026-12-01-kb-workspace-template.sql"));
        jdbc.execute(templateSql);
        jdbc.execute(templateSql);
        jdbc.execute(Files.readString(Path.of("../sql/postgresql/增量/2026-12-24-kb-cover-image.sql")));
        jdbc.execute(Files.readString(Path.of("../sql/postgresql/增量/2026-12-24-kb-watermark.sql")));
        var coverSql = Files.readString(Path.of("../sql/postgresql/增量/2026-12-08-kb-cover-colors.sql"));
        jdbc.execute(coverSql);
        jdbc.execute(coverSql);
        tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        KbStore store = new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class));
        group = orgId("GROUP");
        shanghai = orgId("SHANGHAI");
        ningbo = orgId("NINGBO");
        store.saveMembership(group, 10, true);
        store.saveMembership(shanghai, 20, true);
        store.saveMembership(ningbo, 30, true);
        store.saveMembership(shanghai, 40, false);
        store.saveMembership(ningbo, 40, false);
        AdminUserApi users = mock(AdminUserApi.class);
        when(users.getUser(anyLong())).thenAnswer(call -> new AdminUserRespDTO()
                .setId(call.getArgument(0)).setStatus(0));
        identity = new KbIdentityService(store, users, mock(PermissionApi.class));
        var covers = new KbCoverImages(path -> Files.isRegularFile(privateFiles.resolve(path.substring(1))),
                UnaryOperator.identity());
        service = new KbSpaceService(store, identity, covers, searchSettings);
        var nodeStore = new KbNodeStore(sessionTemplate.getMapper(KbNodeMapper.class));
        nodes = new KbNodeService(nodeStore, store, service);
        documentStore = new KbDocumentStore(sessionTemplate.getMapper(KbDocumentMapper.class));
        numberRules = mock(NumberRuleApi.class);
        attributes = new KbAttributeService(sessionTemplate.getMapper(KbAttributeMapper.class), new ObjectMapper(), nodes, service, store, identity);
        documents = new KbDocumentService(documentStore, nodeStore, nodes, store, service, identity,
                new KbPrivateFiles(privateFiles.toString()), tx, attributes, numberRules);
        reviewUsers = users;
        reviewNotifications = mock(DingTalkNotificationQueue.class);
        reviews = new KbReviewService(sessionTemplate.getMapper(KbReviewMapper.class), nodes, nodeStore, documentStore, service, store, identity, reviewNotifications);
        var databaseOnly = new KbSearchIndex(new StaticListableBeanFactory().getBeanProvider(OpenSearchClient.class),
                "kb-database-test");
        search = new KbSearchService(sessionTemplate.getMapper(KbSearchMapper.class), tx, service, nodes, nodeStore,
                documentStore, new KbPrivateFiles(privateFiles.toString()), attributes, store, databaseOnly, searchSettings, identity);
        shares = new KbShareService(sessionTemplate.getMapper(KbShareMapper.class), store, nodeStore, nodes, documentStore, identity);
        recycle = new KbRecycleService(sessionTemplate.getMapper(KbRecycleMapper.class),
                new KbPrivateFiles(privateFiles.toString()), nodes, service, store, tx, documentStore);
        archives = new KbArchiveService(nodes, nodeStore, service, documents, documentStore,
                new KbPrivateFiles(privateFiles.toString()), store, new ObjectMapper(), attributes);
        interactions = new KbInteractionService(sessionTemplate.getMapper(KbInteractionMapper.class), nodes, store);
    }

    @Test
    void menuMigrationCanBeRetriedAndLeavesNewRootDisabled() throws Exception {
        jdbc.execute("""
                CREATE SEQUENCE system_menu_seq;
                CREATE TABLE system_menu(
                  id bigint PRIMARY KEY, name text, permission text, type smallint, sort integer, parent_id bigint,
                  path text, icon text, component text, component_name text, status smallint, visible boolean,
                  keep_alive boolean, always_show boolean, deleted smallint NOT NULL DEFAULT 0
                );
                INSERT INTO system_menu(id,name,path,parent_id,status) VALUES (555,'已有菜单','/existing',0,0);
                """);
        var menu = Files.readString(Path.of("../sql/postgresql/增量/2026-11-30-kb-m1-menu.sql"));
        jdbc.execute(menu);
        jdbc.execute(menu);
        assertEquals(1, jdbc.queryForObject("SELECT status FROM system_menu WHERE path='/kb'", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT status FROM system_menu WHERE id=555", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM system_menu WHERE component='kb/space/index'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM system_menu WHERE permission='kb:document:share'", Integer.class));
    }

    @Test
    void cutoverClosesLegacyRoutesWhileKeepingNewKnowledgeAndOtherPmsRoutesAvailable() throws Exception {
        var filter = new KbLegacyCutoverFilter();
        for (String path : List.of("/admin-api/pms/kb/document-share/get", "/admin-api/pms/kb/document/office-source")) {
            var request = new org.springframework.mock.web.MockHttpServletRequest("GET", path);
            var response = new org.springframework.mock.web.MockHttpServletResponse();
            filter.doFilter(request, response, (req, res) -> org.junit.jupiter.api.Assertions.fail("旧接口进入应用"));
            assertEquals(410, response.getStatus());
        }
        for (String path : List.of("/admin-api/kb/share/read", "/admin-api/pms/pm/workbench")) {
            var request = new org.springframework.mock.web.MockHttpServletRequest("GET", path);
            var response = new org.springframework.mock.web.MockHttpServletResponse();
            filter.doFilter(request, response, (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(204));
            assertEquals(204, response.getStatus());
        }
    }

    @Test
    void draftCollaboratorsRemainSubjectToLiveLibraryPermissions() {
        Principal owner = identity.resolve(10);
        Principal reader = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null,
                "草稿协作", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "# 未发布", null, false)));
        assertTrue(documents.get(owner, id).canManageDraftCollaborators());
        assertThrows(ServiceException.class, () -> documents.get(reader, id));
        tx.executeWithoutResult(status -> documents.draftCollaborators(owner, id, List.of(20L)));
        assertEquals(List.of(20L), documents.draftCollaborators(owner, id));
        assertFalse(documents.get(reader, id).canManageDraftCollaborators());
        assertThrows(ServiceException.class, () -> documents.draftCollaborators(reader, id));
        tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                new KbSpaceService.UpdateGrants(service.get(owner, space).revision(), List.of(allActions(10)))));
        assertThrows(ServiceException.class, () -> documents.get(reader, id));
    }

    @Test
    void usesLiveTenantDepartmentAncestorsAfterReparenting() {
        jdbc.execute("""
                CREATE TABLE system_dept(id bigint PRIMARY KEY, tenant_id bigint, parent_id bigint,
                                         status smallint, deleted smallint)
                """);
        jdbc.update("INSERT INTO kb_org_department_source(source_tenant_id,org_id) VALUES (123,?)", shanghai);
        long previous = department(shanghai, 123, 100, null);
        long replacement = department(shanghai, 123, 102, null);
        long child = department(shanghai, 123, 101, previous);
        jdbc.update("INSERT INTO system_dept VALUES (100,123,0,0,0),(101,123,100,0,0),(102,123,0,0,0)");
        var directory = mock(AdminUserApi.class);
        when(directory.getUser(55L)).thenReturn(new AdminUserRespDTO().setId(55L).setStatus(0).setDeptId(101L));
        when(directory.getUserTenantId(55L)).thenReturn(123L);
        var tenantIdentity = new KbIdentityService(new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class)), directory, mock(PermissionApi.class));
        assertEquals(Set.of(child), tenantIdentity.resolve(55L).departments());
        assertEquals(Set.of(previous), tenantIdentity.resolve(55L).ancestorDepartments());
        jdbc.update("UPDATE system_dept SET parent_id=102 WHERE id=101");
        assertEquals(Set.of(replacement), tenantIdentity.resolve(55L).ancestorDepartments());
        jdbc.update("UPDATE system_dept SET status=1 WHERE id=102");
        assertTrue(tenantIdentity.resolve(55L).ancestorDepartments().isEmpty());
    }

    @Test
    void selectsMembersOnlyFromTheRequestedOrganizationAndCurrentDocumentAccess() {

        jdbc.update("""
                INSERT INTO system_users VALUES (20,'sh-account','测试上海人员',0,0,123),
                    (30,'nb-account','测试宁波人员',0,0,124), (55,'directory-account','测试接入人员',0,0,123),
                    (56,'disabled-account','测试停用人员',1,0,123)
                """);
        jdbc.update("INSERT INTO kb_org_department_source(source_tenant_id,org_id) VALUES (123,?)", shanghai);
        AdminUserApi directory = mock(AdminUserApi.class);
        when(directory.getUser(55L)).thenReturn(new AdminUserRespDTO().setId(55L).setStatus(0));
        when(directory.getUserTenantId(55L)).thenReturn(123L);
        var tenantIdentity = new KbIdentityService(new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class)), directory, mock(PermissionApi.class));
        assertEquals(Set.of(shanghai), tenantIdentity.resolve(55L).organizations());
        when(directory.getUserTenantId(55L)).thenReturn(125L);
        assertTrue(tenantIdentity.resolve(55L).organizations().isEmpty());
        var owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null,
                "共享人员搜索", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "# 内容", null, true)));
        var subjects = new KbSubjectController(identity, new KbSubjectService(sessionTemplate.getMapper(KbSubjectMapper.class), new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class)), identity, service, nodes));
        try (var login = mockStatic(SecurityFrameworkUtils.class)) {
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(10L);
            var company = subjects.search(KbSubjectService.Scope.ADMIN, space, group, SubjectType.USER, "测试");
            assertEquals(Set.of(20L, 30L, 55L), company.getData().stream().map(KbSubjectService.Option::id)
                    .collect(java.util.stream.Collectors.toSet()));
            var matches = subjects.search(KbSubjectService.Scope.SPACE, space, shanghai, SubjectType.USER, "测试");
            assertEquals(Set.of(20L, 55L), matches.getData().stream().map(KbSubjectService.Option::id)
                    .collect(java.util.stream.Collectors.toSet()));
            assertEquals(Set.of(20L, 55L), subjects.search(KbSubjectService.Scope.SPACE, space, shanghai,
                    SubjectType.USER, "").getData().stream().map(KbSubjectService.Option::id)
                    .collect(java.util.stream.Collectors.toSet()));
            assertEquals(20, subjects.search(KbSubjectService.Scope.SPACE, space, shanghai,
                    SubjectType.USER, "sh-account").getData().get(0).id());
            assertTrue(subjects.search(KbSubjectService.Scope.SHARE, id, ningbo, SubjectType.USER, "测试").getData().isEmpty());
            assertEquals(20, subjects.search(KbSubjectService.Scope.SHARE, id, shanghai,
                    SubjectType.USER, "20").getData().get(0).id());
            jdbc.update("""
                    INSERT INTO system_users
                    SELECT id,'sh-'||id,'a 测试 '||id,0,0,123 FROM generate_series(100,130) id
                    """);
            assertEquals(List.of(20L), subjects.search(KbSubjectService.Scope.SHARE, id, shanghai,
                    SubjectType.USER, "测试").getData().stream().map(KbSubjectService.Option::id).toList());
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(30L);
            assertThrows(ServiceException.class,
                    () -> subjects.search(KbSubjectService.Scope.SPACE, space, shanghai, SubjectType.USER, "测试"));
        }
    }

    @Test
    void retriesOldSearchFailuresInSmallBatchesAndKeepsFreshEventsMoving() {
        var queue = sessionTemplate.getMapper(KbSearchMapper.class);
        jdbc.update("""
                INSERT INTO kb_search_event(node_id,operation,attempts,dead_at)
                SELECT n,'DELETE',1000,now()-interval '2 hours' FROM generate_series(101,103) n
                """);
        long fresh = jdbc.queryForObject("""
                INSERT INTO kb_search_event(node_id,operation) VALUES (104,'DELETE') RETURNING id
                """, Long.class);
        searchSettings.setFullTextEnabled(false);
        search.consume();
        assertEquals(3, queue.pendingEvents().size());
        searchSettings.setFullTextEnabled(true);
        search.consume();
        assertEquals(1, queue.pendingEvents().size());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM kb_search_event WHERE id=? AND delivered_at IS NOT NULL",
                Integer.class, fresh));
        search.consume();
        assertTrue(queue.pendingEvents().isEmpty());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM kb_search_event WHERE dead_at IS NOT NULL", Integer.class));
    }

    @Test
    void indexRetriesNeverExhaustTheProjectionBudget() {
        var queue = sessionTemplate.getMapper(KbSearchMapper.class);
        long id = jdbc.queryForObject("""
                INSERT INTO kb_search_event(node_id,operation) VALUES (100,'UPSERT') RETURNING id
                """, Long.class);
        for (int i = 0; i < 12; i++) queue.retryIndex(id, 30);
        queue.retryProjection(id);
        assertEquals(1, jdbc.queryForObject("SELECT attempts FROM kb_search_event WHERE id=? AND dead_at IS NULL",
                Integer.class, id));
        for (int i = 1; i < 8; i++) queue.retryProjection(id);
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM kb_search_event WHERE id=? AND dead_at IS NOT NULL",
                Integer.class, id));
        assertTrue(queue.pendingEvents().isEmpty());
    }

    @Test
    void customCoverIsRegisteredAndCanBeCleared() throws Exception {
        Principal owner = identity.resolve(10);
        String url = "/kb-covers/20261224/test_12.png";
        Path image = privateFiles.resolve(url.substring(1));
        Files.createDirectories(image.getParent());
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", image.toFile());
        var input = new KbSpaceService.Create(group, "图片封面", "", Visibility.GRANTED, UUID.randomUUID(),
                List.of(10L), List.of(allActions(10)), "GREEN", url + "?old", true);
        long id = tx.execute(status -> service.create(owner, input));
        var space = service.get(owner, id);
        assertEquals(url, space.coverImage());
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(status -> service.update(owner, id,
                new KbSpaceService.Update(space.revision(), "图片封面", "", Visibility.GRANTED, false, "GREEN", url + ".png", null))));
        tx.executeWithoutResult(status -> service.update(owner, id,
                new KbSpaceService.Update(space.revision(), "改名", "", Visibility.GRANTED)));
        var renamed = service.get(owner, id);
        assertEquals(space.coverImage(), renamed.coverImage());
        assertTrue(renamed.watermarkEnabled());
        tx.executeWithoutResult(status -> service.update(owner, id,
                new KbSpaceService.Update(renamed.revision(), "改名", "", Visibility.GRANTED, false, "GREEN", "", false)));
        assertNull(service.get(owner, id).coverImage());
        assertFalse(service.get(owner, id).watermarkEnabled());
        assertEquals("GREEN", service.get(owner, id).cover());
    }

    @Test
    void templatesCopyStructureWithoutContentOrAclAndGroupsDoNotExposeRevokedSpaces() {
        Principal owner = identity.resolve(10);
        long source = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long top = folder(owner, source, null, "模板一级");
        folder(owner, source, top, "模板二级");
        tx.executeWithoutResult(status -> {
            documents.create(owner, new KbDocumentService.Create(source, top, "源文档", UUID.randomUUID(),
                    KbDocumentStore.DocumentType.RICH_TEXT, "# 源正文", null, true));
            documents.numberRule(owner, source, new KbDocumentService.NumberRuleInput(top, "TMP-", 4, 88));
        });
        var template = new KbTemplateService(new KbTemplateStore(sessionTemplate.getMapper(KbTemplateMapper.class)), service, new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class)), nodes,
                attributes, reviews, documents, new ObjectMapper());
        var groups = new KbSpaceGroupController(identity,
                new KbSpaceGroupService(sessionTemplate.getMapper(KbSpaceGroupMapper.class), service, tx));
        try (var login = mockStatic(SecurityFrameworkUtils.class)) {
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(10L);
            long model = tx.execute(status ->
                    assertDoesNotThrow(() -> template.snapshot(owner, source, "流程模板")));
            var input = new KbSpaceService.Create(group, "模板副本", "", Visibility.GRANTED, UUID.randomUUID(),
                    List.of(10L), List.of(allActions(10)), "#8B5CF6", null, null);
            long copy = tx.execute(status ->
                    assertDoesNotThrow(() -> template.createSpace(owner, model, input)));
            assertEquals(copy, tx.execute(status ->
                    assertDoesNotThrow(() -> template.createSpace(owner, model, input))).longValue());
            var folders = nodes.tree(owner, copy).nodes();
            assertEquals(2, folders.size());
            assertTrue(folders.stream().allMatch(node -> node.type() == KbNodeStore.NodeType.FOLDER));
            assertEquals(1, documents.numberRules(owner, copy).get(0).nextNumber());
            assertEquals("#8B5CF6", service.get(owner, copy).cover());
            assertThrows(ServiceException.class, () -> service.get(identity.resolve(20), copy));
            var starters = List.of(new KbTemplateService.Starter("模板文档", "# 模板正文"));
            long starterTemplate = tx.execute(status -> assertDoesNotThrow(() -> template.save(owner, group, null,
                    new KbTemplateService.Save("入门模板", "含预设文档", true, 1, "BLUE", starters))));
            assertEquals(starters, assertDoesNotThrow(() -> template.get(owner, group, starterTemplate)).documents());
            var newSpace = new KbSpaceService.Create(group, "含文档的库", "", Visibility.GRANTED, UUID.randomUUID(),
                    List.of(10L), List.of(allActions(10)));
            long starterCopy = tx.execute(status ->
                    assertDoesNotThrow(() -> template.createSpace(owner, starterTemplate, newSpace)));
            var starterNode = nodes.tree(owner, starterCopy).nodes().get(0);
            assertEquals("模板文档", starterNode.title());
            assertTrue(documents.get(owner, starterNode.id()).body().contains("模板正文"));
            tx.executeWithoutResult(status -> assertDoesNotThrow(() -> template.save(owner, group, starterTemplate,
                    new KbTemplateService.Save("入门模板", "", false, 1, "BLUE", starters))));
            assertTrue(template.list(owner, group, true).stream().noneMatch(item -> item.id() == starterTemplate));
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(20L);
            long groupId = groups.save(null, new KbSpaceGroupController.Save("常用", Set.of(source))).getData();
            groups.save(groupId, new KbSpaceGroupController.Save("空分组", Set.of()));
            assertTrue(groups.list().getData().get(0).spaceIds().isEmpty());
            groups.save(groupId, new KbSpaceGroupController.Save("常用", Set.of(source)));
            assertEquals(List.of(source), groups.list().getData().get(0).spaceIds());
            tx.executeWithoutResult(status -> service.replaceGrants(owner, source,
                    new KbSpaceService.UpdateGrants(service.get(owner, source).revision(), List.of(allActions(10)))));
            assertTrue(groups.list().getData().get(0).spaceIds().isEmpty());
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(10L);
            assertTrue(groups.list().getData().isEmpty());
            assertThrows(ServiceException.class, () -> groups.delete(groupId));
            assertThrows(ServiceException.class, () -> groups.save(groupId,
                    new KbSpaceGroupController.Save("其他人的分组", Set.of())));
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(20L);
            assertTrue(groups.delete(groupId).getData());
        }
    }

    @Test
    void countsVisibleFilesSeparatelyInSpaceStatistics() throws Exception {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long folder = folder(owner, space, null, "资料目录");
        tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, folder, "已发布文档",
                UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "正文", null, true)));
        tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, folder, "未发布文档",
                UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "草稿", null, false)));
        var upload = documents.stage(owner, space, folder, "资料.txt", new ByteArrayInputStream(new byte[]{65}));
        long file = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, folder, "已发布附件",
                UUID.randomUUID(), KbDocumentStore.DocumentType.FILE, null, upload.id(), true)));
        var controller = new KbSpaceController(service, identity, nodes,
                mock(cn.iocoder.yudao.module.kb.org.KbSubjectService.class), documentStore, new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class)));
        try (var login = mockStatic(SecurityFrameworkUtils.class)) {
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(20L);
            assertEquals(List.of(new KbSpaceController.Statistics(space, 2, 1, 1, 1)),
                    controller.statistics(List.of(space)).getData());
            assertTrue(controller.list().getData().get(0).createdAt() != null);
            tx.executeWithoutResult(status -> nodes.updateAcl(owner, file, new KbNodeService.UpdateAcl(
                    nodes.get(owner, file).revision(), KbNodeStore.AclMode.EXPLICIT, List.of(allActions(10)))));
            assertEquals(List.of(new KbSpaceController.Statistics(space, 1, 1, 0, 1)),
                    controller.statistics(List.of(space)).getData());
        }
    }

    @Test
    void mapsAuthenticatedAndPublicControllersUnderAdminApi() {
        try (var context = new org.springframework.web.context.support.GenericWebApplicationContext()) {
            context.setServletContext(new org.springframework.mock.web.MockServletContext());
            context.getBeanFactory().registerSingleton("kbSpace", new KbSpaceController(service, identity, nodes,
                    mock(cn.iocoder.yudao.module.kb.org.KbSubjectService.class), documentStore, new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class))));
            context.getBeanFactory().registerSingleton("kbShare", new KbShareController(shares, identity,
                    new KbPrivateFiles(privateFiles.toString()), mock(KbOfficePreview.class)));
            context.getBeanFactory().registerSingleton("kbSearch", new KbSearchController(search, identity));
            context.refresh();
            var mapping = new YudaoWebAutoConfiguration().webMvcRegistrations(new WebProperties())
                    .getRequestMappingHandlerMapping();
            mapping.setApplicationContext(context);
            mapping.afterPropertiesSet();
            var routes = mapping.getHandlerMethods().keySet().stream()
                    .flatMap(route -> route.getPatternValues().stream()).collect(java.util.stream.Collectors.toSet());
            assertTrue(routes.containsAll(Set.of("/admin-api/kb/space/list", "/admin-api/kb/share/read",
                    "/admin-api/kb/share/office-source", "/admin-api/kb/search/page", "/admin-api/kb/search/top",
                    "/admin-api/kb/search/children")));
            assertFalse(routes.contains("/kb/share/read"));
        }
    }

    @Test
    void personalWorkspacePaginatesAcrossLibrariesAndFoldersAndRechecksRevocations() {
        var owner = identity.resolve(10);
        var reader = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long folder = folder(owner, space, null, "收藏目录");
        var personal = new KbPersonalService(new KbPersonalStore(sessionTemplate.getMapper(KbPersonalMapper.class)), service, nodes);
        var kind = KbInteractionService.Kind.FAVORITE;
        tx.executeWithoutResult(status -> {
            personal.mark(reader, KbPersonalStore.Target.SPACE, space, kind, true);
            personal.mark(reader, KbPersonalStore.Target.NODE, folder, kind, true);
        });
        assertEquals(2L, personal.page(reader, kind, null, 1, 1).getTotal());
        assertEquals(1, personal.page(reader, kind, null, 2, 1).getList().size());
        assertEquals(folder, personal.page(reader, kind, KbPersonalService.ItemType.FOLDER, 1, 10).getList().get(0).id());
        assertTrue(personal.favorite(reader, KbPersonalStore.Target.SPACE, space));
        tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                new KbSpaceService.UpdateGrants(1, List.of(allActions(10)))));
        assertEquals(0L, personal.page(reader, kind, null, 1, 10).getTotal());
    }

    @Test
    void archivesMetadataAndKeepsInteractionsWithinDocumentAccess() throws Exception {
        Principal owner = identity.resolve(10);
        Principal reader = identity.resolve(20);
        long source = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long destination = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        var definition = new KbAttributeService.DefinitionInput("site", "站点",
                KbAttributeService.Type.TEXT, List.of(), true, true, 0);
        tx.executeWithoutResult(status -> {
            attributes.saveDefinition(owner, source, definition);
            attributes.saveDefinition(owner, destination, definition);
        });
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(source, null, "归档制度",
                UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "# 归档正文", null, false)));
        tx.executeWithoutResult(status -> {
            attributes.update(owner, id, new KbAttributeService.Update(nodes.get(owner, id).revision(),
                    java.util.Map.of("site", "上海"), List.of("制度")));
            documents.update(owner, id, new KbDocumentService.Update(0, "归档制度", "# 归档正文", null, true));
        });
        long comment = tx.execute(status -> interactions.addComment(reader, id,
                new KbInteractionService.AddComment(null, "来自另一组织")));
        tx.executeWithoutResult(status -> {
            interactions.addComment(owner, id, new KbInteractionService.AddComment(comment, "回复"));
            interactions.like(reader, id, true);
            interactions.personal(reader, id, KbInteractionService.Kind.FAVORITE, true);
        });
        assertEquals(2, interactions.get(owner, id).comments().size());
        assertEquals(1, interactions.get(owner, id).likeCount());
        assertEquals(id, interactions.personal(reader, KbInteractionService.Kind.FAVORITE).get(0).id());
        Path archive = privateFiles.resolve("archive-test.zip");
        assertThrows(ServiceException.class, () -> archives.export(reader, source, true, archive));
        archives.export(owner, source, true, archive);
        byte[] zip = Files.readAllBytes(archive);
        Files.delete(archive);
        long target = folder(owner, destination, null, "导入目标目录");
        var ordinaryZip = new ByteArrayOutputStream();
        try (var output = new ZipOutputStream(ordinaryZip)) {
            output.putNextEntry(new ZipEntry("work/report.txt"));
            output.write(new byte[] {1});
            output.closeEntry();
        }
        assertTrue(assertThrows(ServiceException.class, () -> archives.importArchive(owner, destination,
                target, new ByteArrayInputStream(ordinaryZip.toByteArray()))).getMessage().contains("本地文件夹"));
        int imported = tx.execute(status -> {
            try {
                return archives.importArchive(owner, destination, target, new ByteArrayInputStream(zip));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        });
        assertEquals(1, imported);
        long copy = nodes.tree(owner, destination).nodes().stream()
                .filter(node -> Long.valueOf(target).equals(node.parentId()))
                .findFirst().orElseThrow().id();
        assertEquals("上海", attributes.metadata(owner, copy).values().get("site"));
        assertEquals(List.of("制度"), attributes.metadata(owner, copy).labels());
        assertTrue(documents.get(owner, copy).body().contains("归档正文"));
        assertEquals(1, documents.versions(owner, copy).size());
        assertThrows(ServiceException.class, () -> interactions.get(reader, copy));
    }

    @Test
    void storesMarkdownAndRestoresPrivateImagesFromArchive() throws Exception {
        var owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.INTERNAL, List.of());
        byte[] pixel = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aCNsAAAAASUVORK5CYII=");
        var file = documents.stage(owner, space, null, "图示.png", new ByteArrayInputStream(pixel));
        String markdown = """
                # 流程说明

                | 步骤 | 说明 |
                | --- | --- |
                | 1 | **发布** |

                ![流程图][image]

                [image]: kb:%s
                """.formatted(file.id());
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(
                space, null, "操作手册", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, markdown, null, true)));
        var document = documents.get(owner, id);
        assertEquals(markdown, document.body());
        assertEquals(file.id(), documents.readImage(owner, id, document.versionNo(), file.id()).id());
        assertThrows(ServiceException.class, () -> tx.execute(status -> documents.create(owner, new KbDocumentService.Create(
                space, null, "外链", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT,
                "![外链](https://example.org/image.png)", null, true))));

        Path files = privateFiles.resolve("markdown-files.zip");
        archives.export(owner, space, null, false, KbArchiveService.ExportFormat.FILES, files);
        try (var zip = new java.util.zip.ZipFile(files.toFile())) {
            var image = zip.stream().filter(entry -> entry.getName().endsWith("图示.png")).findFirst().orElseThrow();
            assertArrayEquals(pixel, zip.getInputStream(image).readAllBytes());
            String exported = new String(zip.getInputStream(zip.getEntry("操作手册.md")).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(exported.contains("# 流程说明"));
            assertTrue(exported.contains(image.getName()));
            assertFalse(exported.contains("kb:"));
        }

        Path archive = privateFiles.resolve("markdown-archive.zip");
        archives.export(owner, space, false, archive);
        long target = create(owner, group, 10, Visibility.INTERNAL, List.of());
        assertEquals(1, (int) tx.execute(status -> {
            try (var input = Files.newInputStream(archive)) {
                return archives.importArchive(owner, target, null, input);
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }));
        long restored = nodes.tree(owner, target).nodes().get(0).id();
        var restoredDocument = documents.get(owner, restored);
        List<String> sources = new java.util.ArrayList<>();
        cn.iocoder.yudao.module.kb.content.KbMarkdown.validate(restoredDocument.body(), sources::add);
        assertEquals(1, sources.size());
        UUID restoredImage = UUID.fromString(sources.get(0).substring(3));
        assertFalse(file.id().equals(restoredImage));
        assertArrayEquals(pixel, Files.readAllBytes(privateFiles.resolve(
                documents.readImage(owner, restored, restoredDocument.versionNo(), restoredImage).id().toString())));
    }

    @Test
    void exportsOnlySelectedFolderAndKeepsOriginalAttachmentsAndHistory() throws Exception {
        Principal owner = identity.resolve(10);
        long source = create(owner, group, 10, Visibility.INTERNAL, List.of());
        long parent = folder(owner, source, null, "项目资料");
        long other = folder(owner, source, null, "其他目录");
        tx.execute(status -> documents.create(owner, new KbDocumentService.Create(source, other, "不应导出",
                UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "# 其他内容", null, true)));
        byte[] initial = "first version".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] latest = "current version".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var first = documents.stage(owner, source, parent, "原始文件.txt", new ByteArrayInputStream(initial));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(source, parent, "资料",
                UUID.randomUUID(), KbDocumentStore.DocumentType.FILE, null, first.id(), true)));
        var second = documents.stage(owner, source, parent, "原始文件.txt", new ByteArrayInputStream(latest));
        tx.execute(status -> documents.update(owner, id, new KbDocumentService.Update(1, "资料", null, second.id(), true)));

        Path readable = privateFiles.resolve("files-test.zip");
        archives.export(owner, source, parent, false, KbArchiveService.ExportFormat.FILES, readable);
        try (var zip = new java.util.zip.ZipFile(readable.toFile())) {
            assertEquals(2, zip.size());
            assertArrayEquals(latest, zip.getInputStream(zip.getEntry("项目资料/原始文件.txt")).readAllBytes());
            assertNull(zip.getEntry("manifest.json"));
        }

        Path archive = privateFiles.resolve("history-test.zip");
        archives.export(owner, source, parent, true, KbArchiveService.ExportFormat.ARCHIVE, archive);
        long destination = create(owner, group, 10, Visibility.INTERNAL, List.of());
        int imported = tx.execute(status -> {
            try (var input = Files.newInputStream(archive)) {
                return archives.importArchive(owner, destination, null, input);
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        });
        assertEquals(1, imported);
        var importedNodes = nodes.tree(owner, destination).nodes();
        assertEquals(Set.of("项目资料", "资料"), importedNodes.stream().map(KbNodeService.NodeView::title)
                .collect(java.util.stream.Collectors.toSet()));
        long restored = importedNodes.stream().filter(node -> node.type() == KbNodeStore.NodeType.DOCUMENT)
                .findFirst().orElseThrow().id();
        assertEquals(2, documents.versions(owner, restored).size());
        assertArrayEquals(initial, Files.readAllBytes(privateFiles.resolve(
                documents.readAttachment(owner, restored, 1, false).id().toString())));
        assertArrayEquals(latest, Files.readAllBytes(privateFiles.resolve(
                documents.readAttachment(owner, restored, 2, false).id().toString())));
    }

    @Test
    void watermarkFollowsSpaceForExistingDocumentsAndLinks() {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null, "水印测试",
                UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "# 内容", null, true)));
        var link = tx.execute(status -> shares.create(owner, id, new KbShareService.Create(
                KbShareService.Scope.PUBLIC, Instant.now().plusSeconds(600), null, List.of())));
        assertFalse(shares.read(link.token(), null, null).watermarkEnabled());
        for (boolean enabled : List.of(true, false)) {
            var current = service.get(owner, space);
            tx.executeWithoutResult(status -> service.update(owner, space, new KbSpaceService.Update(
                    current.revision(), current.name(), "", current.visibility(), false, null, null, enabled)));
            assertEquals(enabled, shares.read(link.token(), null, null).watermarkEnabled());
            assertEquals(enabled, documents.get(owner, id).watermarkEnabled());
        }
    }

    @Test
    void permanentManualLinkFollowsPublishedVersionsAndCanBeRevoked() throws Exception {
        var owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(20)));
        long id = tx.execute(s -> documents.create(owner, new KbDocumentService.Create(space, null, "使用说明",
                UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "第一版", null, true)));
        var input = new ObjectMapper().readValue("""
                {"scope":"PUBLIC","permanent":true,"recipients":[]}
                """, KbShareService.Create.class);
        var link = tx.execute(s -> shares.create(owner, id, input));
        var member = tx.execute(s -> shares.create(owner, id, new KbShareService.Create(
                KbShareService.Scope.MEMBER, null, null, List.of(20L), true)));
        assertEquals(2, shares.list(owner, id).size());
        assertTrue(shares.list(owner, id).stream().allMatch(row -> row.expiresAt() == null));
        assertEquals(1, service.activePublicShares(owner, space));
        assertEquals(new KbShareService.AccessStatus(false, false), shares.accessStatus(link.token(), null));
        assertThrows(ServiceException.class, () -> shares.read(member.token(), null, null));
        assertThrows(ServiceException.class, () -> shares.read(member.token(), null, 30L));
        tx.execute(s -> documents.update(owner, id, new KbDocumentService.Update(1, "使用说明", "草稿", null, false)));
        assertEquals("第一版", shares.read(link.token(), null, null).body());
        tx.execute(s -> documents.update(owner, id, new KbDocumentService.Update(1, "使用说明", "第二版", null, true)));
        assertEquals("第二版", shares.read(link.token(), null, null).body());
        assertEquals("第二版", shares.read(member.token(), null, 20L).body());
        tx.executeWithoutResult(s -> nodes.updateAcl(owner, id, new KbNodeService.UpdateAcl(
                nodes.get(owner, id).revision(), KbNodeStore.AclMode.EXPLICIT, null, false, true)));
        assertEquals(0, service.activePublicShares(owner, space));
        assertThrows(ServiceException.class, () -> shares.read(link.token(), null, null));
        assertEquals("第二版", shares.read(member.token(), null, 20L).body());
        tx.executeWithoutResult(s -> service.replaceGrants(owner, space,
                new KbSpaceService.UpdateGrants(service.get(owner, space).revision(), List.of(allActions(10)), false)));
        assertThrows(ServiceException.class, () -> shares.read(member.token(), null, 20L));
    }

    @Test
    void onlyExplicitPermanentSharesCanOmitExpiration() throws Exception {
        var owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        long id = tx.execute(s -> documents.create(owner, new KbDocumentService.Create(space, null, "限时分享",
                UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "说明", null, true)));
        var json = new ObjectMapper().findAndRegisterModules();
        var missing = json.readValue("""
                {"scope":"PUBLIC","recipients":[]}
                """, KbShareService.Create.class);
        var scope = KbShareService.Scope.PUBLIC;
        Instant expiry = Instant.now().plusSeconds(600).truncatedTo(ChronoUnit.SECONDS);
        for (var invalid : List.of(missing,
                new KbShareService.Create(scope, expiry, null, List.of(), true),
                new KbShareService.Create(scope, Instant.now().minusSeconds(1), null, List.of()),
                new KbShareService.Create(scope, Instant.now().plus(Duration.ofDays(366)), null, List.of()))) {
            assertThrows(ServiceException.class, () -> tx.execute(s -> shares.create(owner, id, invalid)));
        }
        var timed = json.readValue("""
                {"scope":"PUBLIC","expiresAt":"%s","recipients":[]}
                """.formatted(expiry), KbShareService.Create.class);
        var link = tx.execute(s -> shares.create(owner, id, timed));
        assertEquals(expiry, shares.list(owner, id).get(0).expiresAt());
        assertEquals("说明", shares.read(link.token(), null, null).body());
        jdbc.update("UPDATE kb_share SET expires_at=CURRENT_TIMESTAMP WHERE id=?", link.id());
        assertThrows(ServiceException.class, () -> shares.read(link.token(), null, null));
        assertEquals(0, service.activePublicShares(owner, space));
    }

    @Test
    void validatesMemberShareRevocationAndRecycleLifecycle() {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null, "版本发布",
                UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "# 内容", null, true)));
        Instant expiry = Instant.now().plusSeconds(600);
        var member = tx.execute(status -> shares.create(owner, id,
                new KbShareService.Create(KbShareService.Scope.MEMBER, expiry, null, List.of(20L))));
        var publicShare = tx.execute(status -> shares.create(owner, id,
                new KbShareService.Create(KbShareService.Scope.PUBLIC, expiry, null, List.of())));
        assertEquals(new KbShareService.AccessStatus(true, false), shares.accessStatus(member.token(), null));
        assertEquals(new KbShareService.AccessStatus(false, false), shares.accessStatus(member.token(), 20L));
        assertThrows(ServiceException.class, () -> shares.accessStatus(member.token(), 30L));
        assertEquals(new KbShareService.AccessStatus(false, false), shares.accessStatus(publicShare.token(), null));
        var protectedShare = tx.execute(status -> shares.create(owner, id,
                new KbShareService.Create(KbShareService.Scope.PUBLIC, expiry, "demo-code", List.of())));
        assertEquals(new KbShareService.AccessStatus(false, true), shares.accessStatus(protectedShare.token(), null));
        assertThrows(ServiceException.class, () -> shares.read(protectedShare.token(), null, null));
        assertEquals("版本发布", shares.read(protectedShare.token(), "demo-code", null).title());
        tx.executeWithoutResult(status -> shares.revoke(owner, id, protectedShare.id()));
        assertThrows(ServiceException.class, () -> shares.accessStatus(protectedShare.token(), null));
        assertEquals("版本发布", shares.read(member.token(), null, 20L).title());
        assertThrows(ServiceException.class, () -> shares.read(member.token(), null, null));
        assertThrows(ServiceException.class, () -> shares.read(member.token(), null, 30L));
        assertEquals("版本发布", shares.read(publicShare.token(), null, null).title());
        assertEquals(1, service.activePublicShares(owner, space));
        tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                new KbSpaceService.UpdateGrants(service.get(owner, space).revision(),
                        List.of(allActions(10), allActions(20)), true)));
        assertEquals(0, service.activePublicShares(owner, space));
        assertThrows(ServiceException.class, () -> shares.read(publicShare.token(), null, null));
        var rootRevokeOnlyShare = tx.execute(status -> shares.create(owner, id,
                new KbShareService.Create(KbShareService.Scope.PUBLIC, null, null, List.of(), true)));
        long defaultRevision = service.get(owner, space).revision();
        tx.executeWithoutResult(status -> nodes.setDefaultAcl(owner, space, defaultRevision, null, true));
        assertEquals(defaultRevision, service.get(owner, space).revision());
        assertThrows(ServiceException.class, () -> shares.read(rootRevokeOnlyShare.token(), null, null));
        var defaultAclShare = tx.execute(status -> shares.create(owner, id,
                new KbShareService.Create(KbShareService.Scope.PUBLIC, expiry, null, List.of())));
        tx.executeWithoutResult(status -> nodes.setDefaultAcl(owner, space, service.get(owner, space).revision(),
                List.of(allActions(10), allActions(20)), true));
        assertThrows(ServiceException.class, () -> shares.read(defaultAclShare.token(), null, null));
        var nodeAclShare = tx.execute(status -> shares.create(owner, id,
                new KbShareService.Create(KbShareService.Scope.PUBLIC, expiry, null, List.of())));
        tx.executeWithoutResult(status -> nodes.updateAcl(owner, id, new KbNodeService.UpdateAcl(
                nodes.get(owner, id).revision(), KbNodeStore.AclMode.EXPLICIT,
                List.of(allActions(10), allActions(20)), false, true)));
        var revokeOnlyShare = tx.execute(status -> shares.create(owner, id,
                new KbShareService.Create(KbShareService.Scope.PUBLIC, expiry, null, List.of())));
        long aclRevision = nodes.get(owner, id).revision();
        tx.executeWithoutResult(status -> nodes.updateAcl(owner, id, new KbNodeService.UpdateAcl(
                aclRevision, KbNodeStore.AclMode.EXPLICIT, null, false, true)));
        assertEquals(aclRevision, nodes.get(owner, id).revision());
        assertThrows(ServiceException.class, () -> shares.read(revokeOnlyShare.token(), null, null));
        assertThrows(ServiceException.class, () -> shares.read(nodeAclShare.token(), null, null));
        assertEquals("版本发布", shares.read(member.token(), null, 20L).title());
        tx.executeWithoutResult(status -> nodes.recycle(owner, id, nodes.get(owner, id).revision()));
        var recycled = recycle.list(owner, space, true).get(0);
        var preview = new KbRecycleService.PreviewTarget(space, id, recycled.revision(), id);
        assertEquals("# 内容", recycle.preview(owner, preview).body());
        assertThrows(ServiceException.class, () -> recycle.preview(identity.resolve(20), preview));
        assertThrows(ServiceException.class, () -> recycle.preview(owner,
                new KbRecycleService.PreviewTarget(space, id, recycled.revision(), id + 1)));
        assertThrows(ServiceException.class, () -> shares.read(member.token(), null, 20L));
        tx.executeWithoutResult(status -> recycle.restore(owner, id,
                new KbRecycleService.Restore(space, null, recycled.revision())));
        assertThrows(ServiceException.class, () -> recycle.preview(owner, preview));
        assertEquals("版本发布", shares.read(member.token(), null, 20L).title());
        tx.executeWithoutResult(status -> nodes.recycle(owner, id, nodes.get(owner, id).revision()));
        var entry = recycle.list(owner, space, true).get(0);
        tx.executeWithoutResult(status -> recycle.purge(owner, space, id, entry.revision()));
        assertTrue(recycle.list(owner, space, true).isEmpty());
        assertThrows(ServiceException.class, () -> shares.read(member.token(), null, 20L));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KB_TEST_OPENSEARCH_URL", matches = "http://(?:localhost|127[.]0[.]0[.]1):[0-9]+")
    void recallsFromOpenSearchAndFiltersAttributesAndAccess() throws Exception {
        withSearchIndex((client, alias, index, indexedSearch) -> {
            Principal owner = identity.resolve(10);
            Principal reader = identity.resolve(20);
            long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
            attributes.saveDefinition(owner, space, new KbAttributeService.DefinitionInput("site", "站点",
                    KbAttributeService.Type.MULTISELECT, List.of("上海", "浦东", "宁波"), false, true, 0));
            long parent = folder(owner, space, null, "项目资料");
            long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, parent,
                    "OpenSearch", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT,
                    "# 索引检索词\n\n试剂需要按规程管理", null, true)));
            long revision = attributes.metadata(owner, id).revision();
            tx.executeWithoutResult(status -> attributes.update(owner, id, new KbAttributeService.Update(
                    revision, Map.of("site", "[\"上海\",\"浦东\"]"), List.of())));
            indexedSearch.consume();
            client.indices().refresh(request -> request.index(alias));
            indexedSearch.warmUpSearch();
            assertEquals(List.of(id), index.search("索引检索词", Set.of(space)).stream()
                    .map(KbSearchIndex.Match::id).toList());
            assertTrue(index.search("索引检索词", Set.of(space + 1)).isEmpty());
            assertEquals(List.of(id), index.search("试剂 管理", Set.of(space)).stream()
                    .map(KbSearchIndex.Match::id).toList());
            var before = client.indices().getAlias(request -> request.name(alias)).result().keySet();
            var platform = new Principal(10, true, owner.organizations(), owner.ancestorOrganizations(),
                    Set.of(), Set.of(), owner.administeredOrganizations());
            assertEquals(1L, tx.execute(status -> indexedSearch.rebuild(platform)).longValue());
            assertFalse(before.equals(client.indices().getAlias(request -> request.name(alias)).result().keySet()));
            assertEquals(List.of(id), index.search("试剂 管理", Set.of(space)).stream()
                    .map(KbSearchIndex.Match::id).toList());
            var json = new ObjectMapper();
            String filters = json.writeValueAsString(Map.of(
                    "site", json.writeValueAsString(List.of("浦东", "上海"))));
            var query = new KbSearchService.Query(space, "索引检索词", null, null, null, null, 1, 10,
                    null, null, null, null, filters);
            // Keep the projection identity for staleness checks, and make the SQL fallback miss this term.
            jdbc.update("UPDATE kb_search_entry SET searchable_text='database fallback differs' WHERE node_id=?", id);
            var rows = indexedSearch.search(reader, query).getList();
            assertEquals(List.of(id), rows.stream().map(KbSearchService.Result::id).toList());
            assertEquals(List.of(id), indexedSearch.top(reader, query).stream().map(KbSearchService.Result::id).toList());
            assertEquals("[\"上海\",\"浦东\"]", rows.get(0).attributes().get("site"));
            assertTrue(indexedSearch.search(reader, new KbSearchService.Query(
                    space, "索引检索词", null, "site", "宁波", null, 1, 10)).getList().isEmpty());
            tx.executeWithoutResult(status -> nodes.updateAcl(owner, id, new KbNodeService.UpdateAcl(
                    nodes.get(owner, id).revision(), KbNodeStore.AclMode.EXPLICIT, List.of(allActions(10), allActions(20)))));
            tx.executeWithoutResult(status -> nodes.updateAcl(owner, parent, new KbNodeService.UpdateAcl(
                    nodes.get(owner, parent).revision(), KbNodeStore.AclMode.EXPLICIT, List.of(allActions(10)))));
            assertEquals(List.of(id), index.search("索引检索词", Set.of(space)).stream()
                    .map(KbSearchIndex.Match::id).toList());
            var hidden = indexedSearch.search(reader, query);
            assertTrue(hidden.getList().isEmpty());
            assertTrue(indexedSearch.top(reader, query).isEmpty());
            assertEquals(0L, hidden.getTotal().longValue());
            assertEquals(List.of(id), indexedSearch.search(owner, query).getList().stream()
                    .map(KbSearchService.Result::id).toList());
            tx.executeWithoutResult(status -> nodes.updateAcl(owner, parent, new KbNodeService.UpdateAcl(
                    nodes.get(owner, parent).revision(), KbNodeStore.AclMode.INHERIT, null)));
            assertEquals(1L, indexedSearch.search(reader, query).getTotal().longValue());
            tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                    new KbSpaceService.UpdateGrants(1, List.of(allActions(10)))));
            assertTrue(indexedSearch.search(reader, query).getList().isEmpty());

            client.indices().putSettings(request -> request.index(alias)
                    .settings(settings -> settings.blocksWrite(true)));
            long duringOutage = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(
                    space, parent, "补发验证", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT,
                    "备份需要定期检查", null, true)));
            long outageEvents = jdbc.queryForObject(
                    "SELECT count(*) FROM kb_search_event WHERE node_id=?", Long.class, duringOutage);
            assertTrue(outageEvents > 0);
            indexedSearch.consume();
            assertEquals(outageEvents, jdbc.queryForObject("""
                    SELECT count(*) FROM kb_search_event
                    WHERE node_id=? AND delivered_at IS NULL AND dead_at IS NULL AND attempts=0 AND available_at>CURRENT_TIMESTAMP
                    """, Long.class, duringOutage).longValue());
            client.indices().putSettings(request -> request.index(alias)
                    .settings(settings -> settings.blocksWrite(false)));
            jdbc.update("UPDATE kb_search_event SET available_at=CURRENT_TIMESTAMP WHERE node_id=?", duringOutage);
            indexedSearch.consume();
            assertEquals(outageEvents, jdbc.queryForObject("""
                    SELECT count(*) FROM kb_search_event WHERE node_id=? AND delivered_at IS NOT NULL
                    """, Long.class, duringOutage).longValue());
            client.indices().refresh(request -> request.index(alias));
            assertEquals(List.of(duringOutage), index.search("备份 检查", Set.of(space)).stream()
                    .map(KbSearchIndex.Match::id).toList());
        });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KB_TEST_OPENSEARCH_URL", matches = "http://(?:localhost|127[.]0[.]0[.]1):[0-9]+")
    void rankedSearchSkipsHiddenBatchesAndUnionsOnlyCurrentVersions() throws Exception {
        withSearchIndex((client, alias, index, indexedSearch) -> {
            Principal owner = identity.resolve(10);
            Principal reader = identity.resolve(20);
            long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
            long restricted = folder(owner, space, null, "独立授权");
            long child = folder(owner, space, restricted, "子目录");
            tx.executeWithoutResult(s -> nodes.updateAcl(owner, restricted, new KbNodeService.UpdateAcl(
                    nodes.get(owner, restricted).revision(), KbNodeStore.AclMode.EXPLICIT, List.of(allActions(10)))));
            jdbc.update("""
                    INSERT INTO kb_node(space_id,parent_id,node_type,title,created_by,request_id,draft)
                    SELECT ?,?,'DOCUMENT','受限记录'||i,10,gen_random_uuid(),false FROM generate_series(1,2040) i
                    """, space, child);
            jdbc.execute("""
                    INSERT INTO kb_document(node_id,space_id,document_type,version_no,published_at)
                    SELECT id,space_id,'RICH_TEXT',1,now() FROM kb_node WHERE node_type='DOCUMENT'
                    """);
            jdbc.execute("""
                    INSERT INTO kb_document_version(node_id,version_no,title,body,editor_id)
                    SELECT id,1,title,'试剂 保存',10 FROM kb_node WHERE node_type='DOCUMENT'
                    """);
            jdbc.execute("""
                    INSERT INTO kb_search_entry(generation_id,node_id,space_id,event_id,version_no,searchable_text)
                    SELECT a.generation_id,n.id,n.space_id,0,1,'试剂 保存'
                    FROM kb_search_alias a CROSS JOIN kb_node n WHERE a.name='active' AND n.node_type='DOCUMENT'
                    """);
            long visible = tx.execute(s -> documents.create(owner, new KbDocumentService.Create(space, null,
                    "普通文档", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT,
                    "试剂在指定位置按规定保存，包含额外的说明文字。", null, true)));
            search.consume();
            var mapper = sessionTemplate.getMapper(KbSearchMapper.class);
            long generation = mapper.activeGeneration();
            index.rebuild(after -> mapper.indexPage(generation, after));

            var words = new KbSearchService.Query(null, "试剂 保存", null, null, null, null, 1, 1);
            // 前面的高分文档均不可见，可见文档依靠不连续分词命中。
            assertEquals(2041L, indexedSearch.search(owner, words).getTotal().longValue());
            assertEquals(2041L, indexedSearch.search(owner, new KbSearchService.Query(
                    space, "试剂 保存", null, null, null, null, 500, 5)).getTotal().longValue());
            assertEquals(1L, indexedSearch.search(reader, words).getTotal().longValue());
            assertEquals(List.of(visible), indexedSearch.top(reader, words).stream().map(KbSearchService.Result::id).toList());
            assertEquals(visible, indexedSearch.search(reader, new KbSearchService.Query(
                    space, "试剂", null, null, null, null, 1, 5)).getList().get(0).id());

            jdbc.update("UPDATE kb_search_entry SET event_id=event_id+1 WHERE node_id=?", visible);
            assertTrue(indexedSearch.top(reader, words).isEmpty());
            assertEquals(0L, indexedSearch.search(reader, words).getTotal().longValue());
            assertTrue(indexedSearch.top(identity.resolve(30), words).isEmpty());
            assertThrows(ServiceException.class, () -> indexedSearch.top(reader,
                    new KbSearchService.Query(null, "试剂", null, null, null, null, 2, 5)));
        });
    }

    @Test
    void browseChildrenPaginatesVisibleSiblingsAndChecksEveryAncestor() {
        var owner = identity.resolve(10);
        var reader = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long first = folder(owner, space, null, "第一页");
        long hidden = folder(owner, space, null, "受限");
        long inner = folder(owner, space, hidden, "下级");
        long leaf = folder(owner, space, inner, "末级");
        long draft = tx.execute(s -> documents.create(owner, new KbDocumentService.Create(space, null,
                "未发布", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "仅作者可见", null, false)));
        long last = folder(owner, space, null, "第二页");
        tx.executeWithoutResult(s -> nodes.updateAcl(owner, hidden, new KbNodeService.UpdateAcl(
                nodes.get(owner, hidden).revision(), KbNodeStore.AclMode.EXPLICIT, List.of(allActions(10)))));

        var page = search.children(reader, space, null, 0, 1);
        assertEquals(List.of(first), page.list().stream().map(KbSearchService.Child::id).toList());
        assertEquals(first, page.nextAfterId().longValue());
        var tail = search.children(reader, space, null, page.nextAfterId(), 1);
        assertEquals(List.of(last), tail.list().stream().map(KbSearchService.Child::id).toList());
        assertNull(tail.nextAfterId());
        assertTrue(search.children(reader, space, inner, 0, 10).list().isEmpty());
        assertEquals(leaf, search.children(owner, space, inner, 0, 10).list().get(0).id());
        assertTrue(search.children(owner, space, null, 0, 10).list().stream().noneMatch(row -> row.id() == draft));
        assertThrows(ServiceException.class, () -> documents.published(owner, space, draft, 1));
        assertTrue(search.children(identity.resolve(30), space, null, 0, 10).list().isEmpty());
        assertThrows(ServiceException.class, () -> search.children(reader, space, null, -1, 10));
        assertThrows(ServiceException.class, () -> search.children(reader, space, null, 0, 101));
    }

    @Test
    void followExactNumberThroughHttpAndOpenOnlyTheCurrentPublishedReference() throws Exception {
        var owner = identity.resolve(10);
        var reader = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long parent = folder(owner, space, null, "制度");
        long id = tx.execute(s -> documents.create(owner, new KbDocumentService.Create(space, parent,
                "现行制度", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "整篇正式原文", null, true)));
        jdbc.update("UPDATE kb_document SET number='SOP-10' WHERE node_id=?", id);
        for (int i = 0; i < 6; i++) {
            long other = tx.execute(s -> documents.create(owner, new KbDocumentService.Create(space, parent,
                    "SOP-10 附件", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "相似编号", null, true)));
            jdbc.update("UPDATE kb_document SET number=? WHERE node_id=?", "SOP-10" + i, other);
        }
        var controller = new KbDocumentController(documents, identity, new KbPrivateFiles(privateFiles.toString()),
                mock(KbOfficePreview.class), recycle, mock(KbVideoUploads.class), mock(KbVideoPlayback.class));
        var mvc = MockMvcBuilders.standaloneSetup(new KbSearchController(search, identity), controller).build();
        var json = new ObjectMapper();
        try (var login = mockStatic(SecurityFrameworkUtils.class)) {
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(20L);
            var children = mvc.perform(get("/kb/search/children").param("spaceId", Long.toString(space))
                    .param("parentId", Long.toString(parent)).param("limit", "1")).andReturn().getResponse();
            assertEquals(200, children.getStatus());
            var child = json.readTree(children.getContentAsByteArray()).at("/data/list/0");
            assertEquals(id, child.required("id").asLong());
            assertEquals(1, child.required("versionNo").asLong());
            assertEquals("SOP-10", child.required("number").asText());
            var result = mvc.perform(get("/kb/search/top").param("pageNo", "1").param("pageSize", "1")
                    .param("exactNumber", " sop-10 ").param("metadataOnly", "true")).andReturn().getResponse();
            assertEquals(200, result.getStatus());
            var ref = json.readTree(result.getContentAsByteArray()).at("/data/0");
            assertEquals(id, ref.required("id").asLong());
            var content = mvc.perform(get("/kb/document/published").param("spaceId", ref.required("spaceId").asText())
                    .param("id", ref.required("id").asText()).param("versionNo", ref.required("versionNo").asText()))
                    .andReturn().getResponse();
            assertEquals(200, content.getStatus());
            assertEquals("整篇正式原文", json.readTree(content.getContentAsByteArray()).at("/data/body").asText());
        }
        assertThrows(ServiceException.class, () -> documents.published(reader, space + 1, id, 1));
        assertThrows(ServiceException.class, () -> documents.published(reader, space, id, 2));
        assertThrows(ServiceException.class, () -> documents.published(identity.resolve(30), space, id, 1));
    }

    @Test
    void topIncludesLiteralMatchesWithoutOpenSearchAndEscapesWildcards() throws Exception {
        var owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        long id = tx.execute(s -> documents.create(owner, new KbDocumentService.Create(space, null,
                "编号 A%_!B", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "正文独有词", null, true)));
        tx.executeWithoutResult(s -> documents.create(owner, new KbDocumentService.Create(space, null,
                "编号 A33x!B", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "对照", null, true)));
        search.consume();
        for (String keyword : List.of("A%_!B", "正文独有词")) {
            var query = new KbSearchService.Query(space, keyword, null, null, null, null, 1, 10);
            assertEquals(List.of(id), search.top(owner, query).stream().map(KbSearchService.Result::id).toList());
        }
        var mvc = MockMvcBuilders.standaloneSetup(new KbSearchController(search, identity)).build();
        try (var login = mockStatic(SecurityFrameworkUtils.class)) {
            for (long userId : List.of(10L, 20L)) {
                login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(userId);
                var response = mvc.perform(get("/kb/search/top").param("pageNo", "1").param("pageSize", "5")
                        .param("keyword", "正文独有词").param("spaceId", Long.toString(space))
                        .param("creatorUserId", "10")).andReturn().getResponse();
                assertEquals(200, response.getStatus());
                var data = new ObjectMapper().readTree(response.getContentAsByteArray()).path("data");
                assertTrue(data.isArray());
                assertEquals(userId == 10 ? 1 : 0, data.size());
                if (userId == 10) assertEquals(1, data.get(0).path("versionNo").asLong());
                var names = mvc.perform(get("/kb/search/top").param("pageNo", "1").param("pageSize", "5")
                        .param("keyword", "正文独有词").param("metadataOnly", "true")).andReturn().getResponse();
                assertEquals(200, names.getStatus());
                assertTrue(new ObjectMapper().readTree(names.getContentAsByteArray()).required("data").isEmpty());
            }
        }
        searchSettings.setFullTextEnabled(false);
        assertTrue(search.top(owner, new KbSearchService.Query(space, "正文独有词", null, null, null, null, 1, 10)).isEmpty());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KB_TEST_OPENSEARCH_URL", matches = "http://(?:localhost|127[.]0[.]0[.]1):[0-9]+")
    @EnabledIfEnvironmentVariable(named = "KB_MCP_SIMULATION", matches = "true")
    void simulateKnowledgeTools() throws Exception {
        var author = identity.resolve(10);
        var store = new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class));
        store.saveMembership(shanghai, 50, false);
        store.saveMembership(ningbo, 60, false);
        var limits = Map.of(50, 1, 30, 3, 60, 10, 40, 25, 20, 25);
        var libraries = new long[25];
        var parents = new long[libraries.length];
        for (int i = 0; i < libraries.length; i++) {
            var grants = new java.util.ArrayList<KbSpaceService.GrantInput>();
            grants.add(allActions(10));
            for (var entry : limits.entrySet()) {
                if (entry.getValue() > i) grants.add(grant(SubjectType.USER, entry.getKey(), false));
            }
            long space = create(author, group, 10, Visibility.GRANTED, grants);
            libraries[i] = space;
            Long parent = null;
            for (int depth = 0; depth < 4; depth++) parent = folder(author, space, parent, "资料层级" + depth);
            parents[i] = parent;
        }
        long hidden = folder(author, libraries[1], parents[1], "项目受限");
        tx.executeWithoutResult(s -> nodes.updateAcl(author, hidden, new KbNodeService.UpdateAcl(
                nodes.get(author, hidden).revision(), KbNodeStore.AclMode.EXPLICIT,
                List.of(allActions(10), grant(SubjectType.USER, 20, false)))));
        withSearchIndex((client, alias, index, indexedSearch) -> {
            var mapper = sessionTemplate.getMapper(KbSearchMapper.class);
            long generation = mapper.activeGeneration();
            Runnable rebuild = () -> index.rebuild(after -> mapper.indexPage(generation, after));
            Runnable revoke = () -> tx.executeWithoutResult(s -> nodes.updateAcl(author, hidden,
                    new KbNodeService.UpdateAcl(nodes.get(author, hidden).revision(),
                            KbNodeStore.AclMode.EXPLICIT, List.of(allActions(10)))));
            new KbMcpScenario(jdbc, tx, identity, documents, indexedSearch)
                    .run(libraries, parents, hidden, rebuild, revoke);
        });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KB_TEST_OPENSEARCH_URL", matches = "http://(?:localhost|127[.]0[.]0[.]1):[0-9]+")
    @EnabledIfEnvironmentVariable(named = "KB_BENCHMARK", matches = "true")
    void benchmarkMultiSpaceSearch() throws Exception {
        Principal owner = identity.resolve(10);
        withSearchIndex((client, alias, index, indexedSearch) ->
                new KbSearchBenchmark(jdbc, sessionTemplate.getMapper(KbSearchMapper.class), index, indexedSearch,
                        documents, identity.resolve(20)).run(() -> create(owner, group, 10, Visibility.GRANTED,
                        List.of(allActions(10), allActions(20))), client, alias));
    }

    @FunctionalInterface
    private interface IndexTest {
        void run(OpenSearchClient client, String alias, KbSearchIndex index, KbSearchService search) throws Exception;
    }

    private void withSearchIndex(IndexTest test) throws Exception {
        String endpoint = System.getenv("KB_TEST_OPENSEARCH_URL");
        String indexName = "kb-test-" + UUID.randomUUID();
        String alias = indexName + "-active";
        var config = new YudaoOpenSearchAutoConfiguration();
        try (var transport = config.openSearchTransport(URI.create(endpoint), "", "", "",
                Duration.ofSeconds(2), Duration.ofSeconds(10))) {
            var client = config.openSearchClient(transport);
            var beans = new StaticListableBeanFactory();
            beans.addBean("client", client);
            var index = new KbSearchIndex(beans.getBeanProvider(
                    OpenSearchClient.class), indexName);
            try {
                var indexedSearch = new KbSearchService(sessionTemplate.getMapper(KbSearchMapper.class), tx,
                        service, nodes, new KbNodeStore(sessionTemplate.getMapper(KbNodeMapper.class)),
                        documentStore, new KbPrivateFiles(privateFiles.toString()), attributes,
                        new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class)), index, searchSettings, identity);
                test.run(client, alias, index, indexedSearch);
            } finally {
                String generations = indexName + "-gen-*";
                if (client.indices().exists(request -> request.index(generations)).value()) {
                    for (String physical : client.indices().get(request -> request.index(generations)).result().keySet()) {
                        client.indices().delete(request -> request.index(physical));
                    }
                }
            }
        }
    }

    @Test
    void auditRequiresSpaceManagementAndUsesExclusiveCursor() {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        var audits = new KbAuditService(service, sessionTemplate.getMapper(KbAuditMapper.class));
        var latest = audits.list(owner, space, null).get(0);
        assertNotNull(latest.occurredAt());
        assertTrue(audits.list(owner, space, latest.id()).stream().allMatch(item -> item.id() < latest.id()));
        assertThrows(ServiceException.class, () -> audits.list(identity.resolve(20), space, null));
    }

    @Test
    void preservesLabelColorWhenAnOlderClientRenamesIt() {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        var labels = sessionTemplate.getMapper(KbLabelMapper.class);
        labels.insert(space, "受控", "#409EFF");
        var label = labels.list(space).get(0);
        assertTrue(labels.update(space, label.id(), "已受控", null));
        assertEquals("#409EFF", labels.list(space).get(0).color());
        assertTrue(labels.update(space, label.id(), "已受控", "#67C23A"));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null,
                "标签验证", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "# 正文", null, true)));
        jdbc.update("INSERT INTO kb_document_label(node_id,label_id) VALUES (?,?)", id, label.id());
        assertEquals("#67C23A", attributes.metadata(owner, id).labelColors().get("已受控"));
    }

    @Test
    void generatesCodesForNewAttributesWithoutOverwritingExistingFields() {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        tx.executeWithoutResult(status -> {
            for (String name : List.of("firstvalue", "firstvalue", "责任部门")) {
                attributes.saveDefinition(owner, space, new KbAttributeService.DefinitionInput("", name,
                        KbAttributeService.Type.TEXT, List.of(), false, true, 0));
            }
            attributes.saveDefinition(owner, space, new KbAttributeService.DefinitionInput("firstvalue", "新名称",
                    KbAttributeService.Type.TEXT, List.of(), false, true, 0));
        });
        var actual = attributes.definitions(owner, space).stream().collect(java.util.stream.Collectors.toMap(
                KbAttributeService.Definition::code, KbAttributeService.Definition::name));
        assertEquals(java.util.Map.of("firstvalue", "新名称", "firstvalue_2", "firstvalue", "field", "责任部门"), actual);
    }

    @Test
    void addsChildrenToPublishedFilesAndDocumentsAndRestoresSubtree() throws Exception {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        var parentFile = documents.stage(owner, space, null, "parent.txt", new ByteArrayInputStream(new byte[]{65}));
        long parent = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null,
                "父文件", UUID.randomUUID(), KbDocumentStore.DocumentType.FILE, null, parentFile.id(), false)));
        assertTrue(nodes.get(owner, parent).draft());
        assertThrows(ServiceException.class, () -> tx.execute(status -> documents.create(owner,
                new KbDocumentService.Create(space, parent, "未发布父文件的子文档", UUID.randomUUID(),
                        KbDocumentStore.DocumentType.RICH_TEXT, "正文", null, true))));
        tx.execute(status -> documents.update(owner, parent,
                new KbDocumentService.Update(0, "父文件", null, null, true)));
        assertFalse(nodes.get(owner, parent).draft());

        long child = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, parent,
                "子文档", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "正文", null, true)));
        var attached = documents.stage(owner, space, child, "child.txt", new ByteArrayInputStream(new byte[]{66}));
        long grandchild = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, child,
                "子文件", UUID.randomUUID(), KbDocumentStore.DocumentType.FILE, null, attached.id(), true)));
        assertEquals(parent, nodes.get(owner, child).parentId().longValue());
        assertEquals(child, nodes.get(owner, grandchild).parentId().longValue());

        long revision = nodes.get(owner, parent).revision();
        assertEquals(3, nodes.recycleImpact(owner, parent, revision).documents());
        tx.executeWithoutResult(status -> nodes.recycle(owner, parent, revision, 3));
        assertThrows(ServiceException.class, () -> nodes.get(owner, grandchild));
        tx.executeWithoutResult(status -> recycle.restore(owner, parent,
                new KbRecycleService.Restore(space, null, revision + 1)));
        assertEquals(parent, nodes.get(owner, child).parentId().longValue());
        assertEquals(child, nodes.get(owner, grandchild).parentId().longValue());
    }

    private KbPermissionPreview permissionPreview() {
        jdbc.execute("ALTER TABLE system_users ADD COLUMN dept_id bigint");
        jdbc.execute("CREATE TABLE system_dept(id bigint PRIMARY KEY, tenant_id bigint, parent_id bigint,"
                + " status smallint, deleted smallint)");
        jdbc.execute("""
                INSERT INTO system_users (id,username,nickname,status,deleted) VALUES
                (10,'owner','管理员',0,0),(20,'project','项目组成员',0,0),(30,'reader','读者',0,0),
                (40,'other','其他人员',0,0),(60,'inactive','已停用',1,0)
                """);
        var store = new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class));
        var subjects = new KbSubjectService(sessionTemplate.getMapper(KbSubjectMapper.class), store, identity,
                service, nodes);
        return new KbPermissionPreview(nodes, service, new KbNodeStore(sessionTemplate.getMapper(KbNodeMapper.class)),
                store, identity, subjects, sessionTemplate.getMapper(KbPermissionMapper.class));
    }

    @Test
    void permissionPreviewMergesSourcesAndRejectsOnlyNewExcessPersonalActions() {
        var preview = permissionPreview();
        var owner = identity.resolve(10);
        long root = department(shanghai, 123, 100, null);
        long child = department(shanghai, 123, 101, root);
        jdbc.update("INSERT INTO kb_department_member VALUES (?,?,?)", child, shanghai, 20L);
        var reader = identity.resolve(20);
        var read = grant(SubjectType.ORG, shanghai, false);
        var editor = new KbSpaceService.GrantInput(SubjectType.DEPT, root, true, Set.of(Action.EDIT), null);
        var edit = new KbSpaceService.GrantInput(SubjectType.USER, 20, false, Set.of(Action.VIEW, Action.EDIT), null);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(read, editor));
        long folder = folder(owner, space, null, "项目");
        var limits = preview.limits(owner, space, folder, List.of(
                new KbPermissionPreview.Subject(SubjectType.ORG, shanghai, false),
                new KbPermissionPreview.Subject(SubjectType.USER, 20, false)));
        assertEquals(2, limits.get(0).members());
        assertEquals(1, limits.get(0).eligible().get(Action.EDIT));
        assertEquals(1, limits.get(1).eligible().get(Action.EDIT));
        var change = new KbPermissionPreview.Change(false, KbNodeStore.AclMode.EXPLICIT, false, List.of(edit));
        var comparison = preview.compare(owner, space, folder, 20, change);
        assertEquals(2, comparison.proposed().libraryGrants().size());
        assertThrows(ServiceException.class, () -> preview.compare(reader, space, folder, 20, change));
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(s -> nodes.updateAcl(owner, folder,
                new KbNodeService.UpdateAcl(1, KbNodeStore.AclMode.EXPLICIT, List.of(allActions(20))))));
        tx.executeWithoutResult(s -> nodes.updateAcl(owner, folder,
                new KbNodeService.UpdateAcl(1, KbNodeStore.AclMode.EXPLICIT, List.of(edit))));
        assertEquals(comparison.proposed().effective(), nodes.get(reader, folder).actions());
        var shrink = new KbPermissionPreview.Change(true, KbNodeStore.AclMode.EXPLICIT, false, List.of(read));
        var onlyView = new KbSpaceService.GrantInput(SubjectType.USER, 20, false, Set.of(Action.VIEW), null);
        var contentOnly = new KbPermissionPreview.Change(false, KbNodeStore.AclMode.EXPLICIT, false, List.of(onlyView));
        var lost = preview.impact(owner, space, folder, contentOnly).changes().examples().get(0).lost();
        assertEquals(Set.of(Action.EDIT), lost);
        var impact = preview.impact(owner, space, null, shrink);
        assertEquals(1, impact.changes().members());
        assertEquals(1, impact.changes().independent());
        assertEquals(Set.of(Action.EDIT), impact.changes().examples().get(0).lost());
        tx.executeWithoutResult(s -> service.replaceGrants(owner, space, new KbSpaceService.UpdateGrants(1, List.of(read))));
        tx.executeWithoutResult(s -> nodes.updateAcl(owner, folder,
                new KbNodeService.UpdateAcl(2, KbNodeStore.AclMode.EXPLICIT, List.of(edit))));
        assertEquals(Set.of(Action.VIEW), nodes.get(reader, folder).actions());
    }

    @Test
    void permissionPreviewUsesLiveTenantParentsAndIgnoresExpiredGrants() {
        var preview = permissionPreview();
        var owner = identity.resolve(10);
        jdbc.update("INSERT INTO kb_org_department_source(source_tenant_id,org_id) VALUES (123,?)", shanghai);
        long previous = department(shanghai, 123, 100, null);
        long replacement = department(shanghai, 123, 102, null);
        department(shanghai, 123, 101, previous);
        jdbc.update("INSERT INTO system_dept VALUES (100,123,0,0,0),(101,123,100,0,0),(102,123,0,0,0)");
        jdbc.update("INSERT INTO system_users VALUES (55,'tenant','租户人员',0,0,123,101)");
        var expired = new KbSpaceService.GrantInput(SubjectType.USER, 55, false,
                Set.of(Action.DOWNLOAD), Instant.now().minusSeconds(5));
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(
                grant(SubjectType.DEPT, previous, true), expired));
        var rows = List.of(new KbPermissionPreview.Subject(SubjectType.DEPT, previous, true),
                new KbPermissionPreview.Subject(SubjectType.DEPT, replacement, true));
        var limits = preview.limits(owner, space, null, rows);
        assertEquals(1, limits.get(0).members());
        assertFalse(limits.get(0).eligible().containsKey(Action.DOWNLOAD));
        jdbc.update("UPDATE system_dept SET parent_id=102 WHERE id=101");
        limits = preview.limits(owner, space, null, rows);
        assertEquals(0, limits.get(0).members());
        assertEquals(1, limits.get(1).members());
        assertFalse(limits.get(1).eligible().containsKey(Action.VIEW));
    }

    @Test
    void permissionPreviewFollowsParentMoveAndRestoresLiveDefaultInheritance() {
        var preview = permissionPreview();
        var owner = identity.resolve(10);
        var reader = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(20)));
        long hidden = folder(owner, space, null, "内部资料");
        long project = folder(owner, space, null, "项目");
        folder(owner, space, project, "子目录");
        tx.executeWithoutResult(s -> nodes.updateAcl(owner, hidden,
                new KbNodeService.UpdateAcl(1, KbNodeStore.AclMode.EXPLICIT, List.of())));
        var move = new KbNodeService.Move(1, space, hidden);
        var impact = preview.moveImpact(owner, project, move);
        assertEquals(2, impact.changes().folders());
        assertEquals(1, impact.changes().members());
        assertTrue(impact.nextSource().contains("内部资料"));
        assertTrue(nodes.get(reader, project).actions().contains(Action.EDIT));
        tx.executeWithoutResult(s -> nodes.move(owner, project, move));
        var proposed = new KbPermissionPreview.Change(false, KbNodeStore.AclMode.EXPLICIT, false,
                List.of(allActions(20)));
        var result = preview.compare(owner, space, project, 20, proposed);
        assertTrue(result.proposed().effective().isEmpty());
        assertTrue(result.proposed().reason().contains("内部资料"));
        assertThrows(ServiceException.class, () -> nodes.get(reader, project));
        tx.executeWithoutResult(s -> nodes.setDefaultAcl(owner, space, 1, List.of(), false));
        assertEquals(KbNodeStore.AclMode.EXPLICIT, nodes.defaultSettings(owner, space).mode());
        assertFalse(nodes.tree(reader, space).rootActions().contains(Action.VIEW));
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(s ->
                nodes.inheritDefaultAcl(owner, space, 1, false)));
        tx.executeWithoutResult(s -> nodes.inheritDefaultAcl(owner, space, 2, false));
        assertEquals(KbNodeStore.AclMode.INHERIT, nodes.defaultSettings(owner, space).mode());
        assertTrue(nodes.tree(reader, space).rootActions().contains(Action.VIEW));
        var content = EnumSet.allOf(Action.class);
        content.remove(Action.DISCOVER);
        var noDiscoveryBit = new KbSpaceService.GrantInput(SubjectType.USER, 20, false, content, null);
        var sameAccess = new KbPermissionPreview.Change(false, KbNodeStore.AclMode.EXPLICIT, false, List.of(noDiscoveryBit));
        assertEquals(0, preview.impact(owner, space, null, sameAccess).changes().members());
    }

    @Test
    void permissionPreviewChecksMoveVersionsAndCrossSpaceMembershipBeforeWriting() {
        var preview = permissionPreview();
        var owner = identity.resolve(10);
        var reader = identity.resolve(20);
        long source = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(20)));
        long target = create(owner, group, 10, Visibility.GRANTED, List.of(grant(SubjectType.ORG, shanghai, false)));
        long parent = folder(owner, target, null, "目标目录");
        long project = folder(owner, source, null, "待移动");
        tx.executeWithoutResult(s -> nodes.updateAcl(owner, project,
                new KbNodeService.UpdateAcl(1, KbNodeStore.AclMode.EXPLICIT, List.of(allActions(20)))));
        long document = tx.execute(s -> documents.create(owner, new KbDocumentService.Create(source, project,
                "公开说明", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "说明", null, true)));
        tx.executeWithoutResult(s -> shares.create(owner, document, new KbShareService.Create(
                KbShareService.Scope.PUBLIC, null, null, List.of(), true)));
        var move = new KbNodeService.Move(2, target, parent);
        var impact = preview.moveImpact(owner, project, move);
        assertEquals(1, impact.publicLinks());
        assertEquals(1, impact.changes().documents());
        assertTrue(impact.changes().examples().get(0).lost().contains(Action.EDIT));
        assertThrows(ServiceException.class, () -> preview.impact(reader, source, project,
                new KbPermissionPreview.Change(false, KbNodeStore.AclMode.INHERIT, false, null)));
        tx.executeWithoutResult(s -> nodes.updateAcl(owner, parent, new KbNodeService.UpdateAcl(1,
                KbNodeStore.AclMode.EXPLICIT, List.of(grant(SubjectType.ORG, shanghai, false)))));
        assertEquals(409, assertThrows(ServiceException.class, () -> tx.executeWithoutResult(s ->
                nodes.move(owner, project, new KbNodeService.Move(2, target, parent, impact.moveVersion())))).getCode());
        String updated = preview.moveImpact(owner, project, move).moveVersion();
        tx.executeWithoutResult(s -> nodes.move(owner, project, new KbNodeService.Move(2, target, parent, updated)));
        assertEquals(target, nodes.get(reader, document).spaceId());
        assertFalse(nodes.get(reader, document).actions().contains(Action.EDIT));
        assertEquals(1, service.activePublicShares(owner, target));
    }

    @Test
    void independentFolderCanRestoreEditingOnlyWithinCurrentLibraryLimit() {
        Principal owner = identity.resolve(10);
        Principal reader = identity.resolve(20);
        var readOnly = grant(SubjectType.USER, 20, false);
        var editor = new KbSpaceService.GrantInput(SubjectType.USER, 20, false,
                EnumSet.of(Action.DISCOVER, Action.VIEW, Action.EDIT), null);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), editor));
        tx.executeWithoutResult(status -> nodes.setDefaultAcl(owner, space, service.get(owner, space).revision(),
                List.of(allActions(10), readOnly), false));
        long parent = folder(owner, space, null, "项目");
        long project = folder(owner, space, parent, "甲项目");
        long sibling = folder(owner, space, parent, "乙项目");
        tx.executeWithoutResult(status -> nodes.updateAcl(owner, project, new KbNodeService.UpdateAcl(
                nodes.get(owner, project).revision(), KbNodeStore.AclMode.EXPLICIT, List.of(allActions(10), editor))));
        assertFalse(nodes.get(reader, parent).actions().contains(Action.EDIT));
        assertFalse(nodes.get(reader, sibling).actions().contains(Action.EDIT));
        assertTrue(nodes.get(reader, project).actions().contains(Action.EDIT));

        tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                new KbSpaceService.UpdateGrants(service.get(owner, space).revision(), List.of(allActions(10), readOnly))));
        assertFalse(nodes.get(reader, project).actions().contains(Action.EDIT));
        assertThrows(ServiceException.class, () -> nodes.require(reader, project, Action.EDIT));
        assertEquals(project, nodes.require(reader, project, Action.VIEW).id());
    }

    @Test
    void crossSpaceSearchRespectsDefaultsAncestorsAndExpiredAccess() {
        Principal owner = identity.resolve(10);
        Principal reader = identity.resolve(20);
        var grants = List.of(allActions(10), allActions(20));
        long first = create(owner, group, 10, Visibility.GRANTED, grants);
        long second = create(owner, group, 10, Visibility.GRANTED, grants);
        long parent = folder(owner, first, null, "受限目录");
        long child = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(first, parent,
                "跨库检索", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "第一份", null, true)));
        long other = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(second, null,
                "跨库检索", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "第二份", null, true)));
        var query = new KbSearchService.Query(null, "跨库检索", null, null, null, null, 1, 10);
        assertEquals(2L, search.search(reader, query).getTotal());
        tx.executeWithoutResult(status -> nodes.updateAcl(owner, child, new KbNodeService.UpdateAcl(
                nodes.get(owner, child).revision(), KbNodeStore.AclMode.EXPLICIT, grants)));
        tx.executeWithoutResult(status -> nodes.updateAcl(owner, parent, new KbNodeService.UpdateAcl(
                nodes.get(owner, parent).revision(), KbNodeStore.AclMode.EXPLICIT, grants)));
        assertEquals(2L, search.search(reader, query).getTotal());
        jdbc.update("UPDATE kb_node_acl SET expires_at=now()-interval '1 minute' WHERE node_id=? AND subject_id=20", parent);
        assertThrows(ServiceException.class, () -> documents.get(reader, child));
        assertEquals(List.of(other), search.search(reader, query).getList().stream().map(KbSearchService.Result::id).toList());
        var emptyPage = new KbSearchService.Query(null, "跨库检索", null, null, null, null, 2, 1);
        assertEquals(1L, search.search(reader, emptyPage).getTotal());
        tx.executeWithoutResult(status -> nodes.setDefaultAcl(owner, second, service.get(owner, second).revision(),
                List.of(allActions(10)), false));
        assertTrue(search.search(reader, query).getList().isEmpty());
        assertThrows(ServiceException.class, () -> documents.get(reader, other));
        assertEquals(2L, search.search(owner, query).getTotal());
    }

    @Test
    void searchesOnlyPublishedDocumentsWithinSelectedFolderSubtree() {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        long parent = folder(owner, space, null, "项目");
        long nested = folder(owner, space, parent, "历史");
        long sibling = folder(owner, space, null, "其它项目");
        long matchingId = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, nested,
                "检索范围测试", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "正文", null, true)));
        tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, sibling,
                "检索范围测试", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "正文", null, true)));
        var scoped = new KbSearchService.Query(space, "检索范围测试", null, null, null, null,
                1, 1, null, null, null, null, null, parent, null);
        var result = search.search(owner, scoped);
        assertEquals(1L, result.getTotal().longValue());
        assertEquals(List.of(matchingId), result.getList().stream().map(KbSearchService.Result::id).toList());
        assertEquals(List.of(matchingId), search.top(owner, scoped).stream().map(KbSearchService.Result::id).toList());
        assertEquals(2L, search.search(owner,
                new KbSearchService.Query(space, "检索范围测试", null, null, null, null, 1, 1))
                .getTotal().longValue());
    }

    @Test
    void publishesRequiredAttributesReviewsAndSearchesOnlyAuthorizedContent() {
        Principal owner = identity.resolve(10);
        Principal reader = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long folder = folder(owner, space, null, "审阅目录");
        tx.executeWithoutResult(status -> {
            attributes.saveDefinition(owner, space, new KbAttributeService.DefinitionInput("site", "站点",
                    KbAttributeService.Type.SELECT, List.of("上海", "宁波"), true, true, 0));
            reviews.saveRule(owner, space, new KbReviewService.RuleInput(null, 12, 30, true));
            reviews.saveRule(owner, space, new KbReviewService.RuleInput(folder, 1, 30, true));
        });
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, folder, "制度", UUID.randomUUID(),
                KbDocumentStore.DocumentType.RICH_TEXT, "# 正文专用检索词", null, false)));
        var publish = new KbDocumentService.Update(0, "制度", "# 正文专用检索词", null, true);
        assertThrows(ServiceException.class, () -> tx.execute(status -> documents.update(owner, id, publish)));
        long revision = attributes.metadata(owner, id).revision();
        tx.executeWithoutResult(status -> attributes.update(owner, id,
                new KbAttributeService.Update(revision, java.util.Map.of("site", "上海"), List.of("制度"))));
        tx.execute(status -> documents.update(owner, id, publish));
        tx.executeWithoutResult(status -> reviews.submit(owner, id, new KbReviewService.Submit(KbReviewService.Result.VALID, "")));
        var today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        assertEquals(today.plusMonths(1), reviews.summary(reader, id).dueDate());
        tx.executeWithoutResult(status -> reviews.submit(owner, id, new KbReviewService.Submit(KbReviewService.Result.PENDING, "")));
        assertEquals(today.plusMonths(1), reviews.summary(reader, id).dueDate());
        jdbc.update("UPDATE kb_review_record SET reviewed_on=? WHERE node_id=? AND result='VALID'", today.minusMonths(1), id);
        reviews.generateReminders();
        reviews.generateReminders();
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM kb_review_reminder WHERE node_id=?", Integer.class, id));
        assertTrue(reviews.reminders(owner, space).isEmpty());
        org.mockito.Mockito.verifyNoInteractions(reviewNotifications);
        assertTrue(reviews.reminders(reader, space).isEmpty());
        jdbc.update("INSERT INTO kb_org_department_source(source_tenant_id,org_id) VALUES (123,?)", shanghai);
        when(reviewUsers.getUserTenantId(20L)).thenReturn(123L);
        tx.executeWithoutResult(status ->
                reviews.saveRule(owner, space, new KbReviewService.RuleInput(folder, 1, 30, true, 20L)));
        assertEquals(20L, reviews.listRules(owner, space).get(1).reminderUserId());
        when(reviewNotifications.exists(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq("kb-periodic-review"), org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(false, true);
        reviews.generateReminders();
        reviews.generateReminders();
        var request = org.mockito.ArgumentCaptor.forClass(DingTalkMessageSendReqDTO.class);
        org.mockito.Mockito.verify(reviewNotifications).enqueue(request.capture(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.eq("kb-periodic-review"));
        assertEquals(List.of(20L), request.getValue().getUserIds());
        assertEquals("kb_periodic_review", request.getValue().getTemplateCode());
        var beans = new StaticListableBeanFactory();
        beans.addBean("reviews", reviews);
        var guard = new KbReviewNotificationGuard(beans.getBeanProvider(KbReviewService.class));
        String businessId = request.getValue().getBusinessId();
        assertTrue(TenantUtils.execute(123L, () -> guard.applicable(businessId, null)));
        assertFalse(TenantUtils.execute(124L, () -> guard.applicable(businessId, null)));
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM kb_review_reminder WHERE node_id=? AND recipient_id=20
                """, Integer.class, id));
        assertTrue(reviews.reminders(owner, space).isEmpty());
        assertEquals(List.of(id), reviews.reminders(reader, space).stream()
                .map(KbReviewService.Summary::nodeId).toList());
        search.consume();
        assertEquals(List.of("制度"), search.searchLabels(reader, space));
        var query = new KbSearchService.Query(space, "专用检索词", "制度", "site", "上海", "PENDING", 1, 10);
        assertEquals(List.of(id), search.search(reader, query).getList().stream().map(KbSearchService.Result::id).toList());
        var multipleStatuses = new KbSearchService.Query(space, "专用检索词", "制度", "site", "上海",
                "UNREVIEWED,PENDING", 1, 10);
        assertEquals(List.of(id), search.search(reader, multipleStatuses).getList().stream()
                .map(KbSearchService.Result::id).toList());
        var excludingStatuses = new KbSearchService.Query(space, "专用检索词", "制度", "site", "上海",
                "UNREVIEWED,ABOLISHED", 1, 10);
        assertTrue(search.search(reader, excludingStatuses).getList().isEmpty());
        var now = java.time.OffsetDateTime.now();
        var creatorAndDate = new KbSearchService.Query(space, null, null, null, null, null, 1, 10,
                null, 10L, now.minusDays(1), now.plusDays(1), "{\"site\":\"上海\"}");
        assertEquals(List.of(id), search.search(reader, creatorAndDate).getList().stream()
                .map(KbSearchService.Result::id).toList());
        var differentCreator = new KbSearchService.Query(space, null, null, null, null, null, 1, 10,
                null, 20L, now.minusDays(1), now.plusDays(1), "{\"site\":\"上海\"}");
        assertTrue(search.search(reader, differentCreator).getList().isEmpty());
        var platform = new Principal(10, true, owner.organizations(), owner.ancestorOrganizations(), Set.of(), Set.of(),
                owner.administeredOrganizations());
        assertEquals(1L, tx.execute(status -> search.rebuild(platform)).longValue());
        assertEquals(1L, search.search(reader, query).getTotal().longValue());
        tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                new KbSpaceService.UpdateGrants(1, List.of(allActions(10)))));
        assertEquals(0L, search.search(reader, query).getTotal().longValue());
        assertEquals(404, assertThrows(ServiceException.class, () -> reviews.summary(reader, id)).getCode());
        assertFalse(TenantUtils.execute(123L, () -> guard.applicable(businessId, null)));
        assertTrue(search.searchLabels(reader, space).isEmpty());
    }

    @Test
    void publishedAttachmentTextRequiresDownloadAndTheSameCurrentVersion() throws Exception {
        var owner = identity.resolve(10);
        var reader = identity.resolve(20);
        var previewOnly = identity.resolve(30);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20),
                new KbSpaceService.GrantInput(SubjectType.USER, 30, false,
                        Set.of(Action.DISCOVER, Action.VIEW, Action.PREVIEW), null)));
        var bytes = new ByteArrayOutputStream();
        try (var word = new org.apache.poi.xwpf.usermodel.XWPFDocument()) {
            word.createParagraph().createRun().setText("原始大小写 AbC-123");
            word.write(bytes);
        }
        var file = documents.stage(owner, space, null, "release.docx", new ByteArrayInputStream(bytes.toByteArray()));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null, "制度",
                UUID.randomUUID(), KbDocumentStore.DocumentType.FILE, null, file.id(), false)));
        assertThrows(ServiceException.class, () -> documents.publishedText(owner, space, id, 0));
        tx.executeWithoutResult(s -> documents.update(owner, id,
                new KbDocumentService.Update(0, "制度", null, null, true)));
        assertEquals(file.id(), documents.readAttachment(previewOnly, id, 1, true).id());
        assertThrows(ServiceException.class, () -> documents.publishedText(previewOnly, space, id, 1));
        assertThrows(ServiceException.class, () -> documents.publishedText(reader, space + 1, id, 1));
        assertThrows(ServiceException.class, () -> documents.publishedText(reader, space, id, 2));

        // 尚未消费任何索引事件也能按需打开正式版，原文大小写不能来自小写搜索投影。
        var controller = new KbDocumentController(documents, identity, new KbPrivateFiles(privateFiles.toString()),
                mock(KbOfficePreview.class), recycle, mock(KbVideoUploads.class), mock(KbVideoPlayback.class));
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        try (var login = mockStatic(SecurityFrameworkUtils.class)) {
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(20L);
            var response = mvc.perform(get("/kb/document/published-text").param("spaceId", Long.toString(space))
                    .param("id", Long.toString(id)).param("versionNo", "1")).andReturn().getResponse();
            assertEquals(200, response.getStatus());
            var data = new ObjectMapper().readTree(response.getContentAsByteArray()).required("data");
            assertEquals("release.docx", data.required("filename").asText());
            assertEquals("原始大小写 AbC-123", data.required("text").asText());
            assertEquals(1, data.required("versionNo").asLong());
        }
        var next = documents.stage(owner, space, null, "current.docx", new ByteArrayInputStream(bytes.toByteArray()));
        var draft = documents.draft(owner, id);
        tx.executeWithoutResult(s -> documents.update(owner, id, new KbDocumentService.Update(
                1, "新版制度", null, next.id(), true, draft.revision(), null)));
        assertThrows(ServiceException.class, () -> documents.publishedText(reader, space, id, 1));
        assertEquals("current.docx", documents.publishedText(reader, space, id, 2).filename());
        tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                new KbSpaceService.UpdateGrants(1, List.of(allActions(10)))));
        assertThrows(ServiceException.class, () -> documents.publishedText(reader, space, id, 2));
    }

    @Test
    void handlesPrivateAttachmentsPublicationVersionsAndRevocation() throws Exception {
        Principal owner = identity.resolve(10);
        Principal sh = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long folder = folder(owner, space, null, "原始文件");
        tx.executeWithoutResult(status -> documents.numberRule(owner, space,
                new KbDocumentService.NumberRuleInput(folder, "SOP-", 3, 1)));
        var fileContent = new ByteArrayOutputStream();
        try (var word = new org.apache.poi.xwpf.usermodel.XWPFDocument()) {
            word.createParagraph().createRun().setText("附件正文唯一关键词");
            word.write(fileContent);
        }
        var attachment = documents.stage(owner, space, folder, "policy.docx",
                new ByteArrayInputStream(fileContent.toByteArray()));
        var abandoned = documents.stage(owner, space, folder, "abandoned.txt",
                new ByteArrayInputStream("Abandoned upload.".getBytes(StandardCharsets.UTF_8)));
        jdbc.update("UPDATE kb_attachment SET created_at=CURRENT_TIMESTAMP-INTERVAL '2 days' WHERE id=?",
                abandoned.id());
        recycle.cleanupFiles();
        assertFalse(Files.exists(privateFiles.resolve(abandoned.id().toString())));
        assertTrue(Files.exists(privateFiles.resolve(attachment.id().toString())));
        assertThrows(ServiceException.class, () -> tx.execute(status -> documents.create(sh,
                new KbDocumentService.Create(space, folder, "越权绑定", UUID.randomUUID(),
                        KbDocumentStore.DocumentType.FILE, null, attachment.id(), false))));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, folder,
                "原始文件", UUID.randomUUID(), KbDocumentStore.DocumentType.FILE, null, attachment.id(), false)));
        assertEquals(404, assertThrows(ServiceException.class, () -> documents.get(sh, id)).getCode());
        assertEquals(1L, tx.execute(status -> documents.update(owner, id,
                new KbDocumentService.Update(0, "已发布文件", null, null, true))).longValue());
        assertEquals("SOP-001", documents.get(sh, id).number());
        assertEquals(attachment.id(), documents.readAttachment(sh, id, 1, true).id());
        var fileQuery = new KbSearchService.Query(space, "policy.docx", null, null, null, null, 1, 10);
        assertEquals(List.of(id), search.search(sh, fileQuery).getList().stream().map(KbSearchService.Result::id).toList());
        search.consume();
        var bodyQuery = new KbSearchService.Query(space, "正文唯一关键词", null, null, null, null, 1, 10);
        when(reviewUsers.getUserList(List.of(10L))).thenReturn(List.of(new AdminUserRespDTO().setId(10L).setNickname("文档创建人")));
        var bodyMatches = search.search(sh, bodyQuery).getList();
        assertEquals(List.of(id), bodyMatches.stream().map(KbSearchService.Result::id).toList());
        assertTrue(bodyMatches.get(0).summary().contains("正文唯一关键词"));
        assertEquals("文档创建人", bodyMatches.get(0).creatorName());

        searchSettings.setFullTextEnabled(false);
        assertFalse(service.get(sh, space).fullTextEnabled());
        assertTrue(search.search(sh, bodyQuery).getList().isEmpty());
        assertEquals("", search.search(sh, fileQuery).getList().get(0).summary());
        for (String keyword : List.of("SOP-001", "已发布文件")) {
            assertEquals(id, search.search(sh, new KbSearchService.Query(space, keyword, null, null, null, null, 1, 10))
                    .getList().get(0).id());
        }
        assertThrows(ServiceException.class, () -> search.reindexSpace(owner, space));
        searchSettings.setFullTextEnabled(true);
        assertEquals(1L, search.search(sh, bodyQuery).getTotal().longValue());
        assertEquals(409, assertThrows(ServiceException.class, () -> tx.execute(status -> documents.update(owner, id,
                new KbDocumentService.Update(0, "冲突版本", null, null, false)))).getCode());
        assertEquals("已发布文件", documents.version(sh, id, 1).title());
        tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                new KbSpaceService.UpdateGrants(1, List.of(allActions(10)))));
        assertEquals(404, assertThrows(ServiceException.class, () -> documents.readAttachment(sh, id, 1, true)).getCode());
        assertTrue(search.search(sh, fileQuery).getList().isEmpty());
        assertTrue(search.search(sh, bodyQuery).getList().isEmpty());
        tx.executeWithoutResult(status -> nodes.recycle(owner, id, nodes.get(owner, id).revision()));
        jdbc.update("UPDATE kb_node SET recycled_at=CURRENT_TIMESTAMP-INTERVAL '31 days' WHERE id=?", id);
        recycle.cleanupFiles();
        assertTrue(Files.exists(privateFiles.resolve(attachment.id().toString())));
        assertEquals(id, recycle.list(owner, space, true).get(0).id());
    }

    @Test
    void issuedOfficePreviewIsRecheckedAfterAccessRevocation() throws Exception {
        Principal owner = identity.resolve(10);
        Principal reader = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        var content = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(content)) {
            for (String entry : List.of("[Content_Types].xml", "word/document.xml")) {
                zip.putNextEntry(new ZipEntry(entry));
                zip.write("<document/>".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        var staged = documents.stage(owner, space, null, "policy.docx", new ByteArrayInputStream(content.toByteArray()));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null,
                "Office 文件", UUID.randomUUID(), KbDocumentStore.DocumentType.FILE, null, staged.id(), true)));
        var preview = new KbOfficePreview(documents, identity, new ObjectMapper(),
                "https://docs.example.test", "http://localhost/admin-api/callback", "synthetic-test-signing-key");
        var response = preview.configuration(reader, id, 1);
        var config = (java.util.Map<?, ?>) response.get("config");
        var file = (java.util.Map<?, ?>) config.get("document");
        String url = (String) file.get("url");
        String ticket = url.split("ticket=", 2)[1];
        String authorization = officeSourceAuthorization(url);
        assertEquals(404, assertThrows(ServiceException.class, () -> preview.resolve(ticket, null)).getCode());
        assertEquals(staged.id(), preview.resolve(ticket, authorization).id());
        var shared = tx.execute(status -> shares.create(owner, id,
                new KbShareService.Create(KbShareService.Scope.PUBLIC, null, "访问码123", List.of(), true)));
        assertThrows(ServiceException.class, () -> shares.preview(shared.token(), "错误码", null));
        var readAccess = shares.preview(shared.token(), "访问码123", null);
        var sharedResponse = preview.shareConfiguration(readAccess.shareId(), readAccess.version(), null, readAccess.attachment());
        var sharedConfig = (java.util.Map<?, ?>) sharedResponse.get("config");
        var sharedFile = (java.util.Map<?, ?>) sharedConfig.get("document");
        String sharedUrl = (String) sharedFile.get("url");
        var sharedTicket = preview.shareTicket(sharedUrl.split("ticket=", 2)[1], officeSourceAuthorization(sharedUrl));
        assertEquals(staged.id(), shares.fromTicket(sharedTicket.resource(), sharedTicket.version(), null).id());
        tx.executeWithoutResult(status -> shares.revoke(owner, id, shared.id()));
        assertThrows(ServiceException.class, () -> shares.fromTicket(sharedTicket.resource(), sharedTicket.version(), null));
        tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                new KbSpaceService.UpdateGrants(1, List.of(allActions(10)))));
        assertEquals(404, assertThrows(ServiceException.class, () -> preview.resolve(ticket, authorization)).getCode());
    }

    private static String officeSourceAuthorization(String url) {
        return "Bearer " + cn.hutool.jwt.JWTUtil.createToken(java.util.Map.of("payload", java.util.Map.of("url", url)),
                "synthetic-test-signing-key".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void publishingWithoutANumberRuleLeavesNumberEmpty() {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.INTERNAL, List.of(allActions(10)));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null,
                "无编号文档", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "正文", null, true)));
        assertNull(documents.get(owner, id).number());
        assertTrue(documentStore.numberRules(space).isEmpty());
    }

    @Test
    void sharedCatalogReturnsEnabledRulesWithTheirOwningTenants() {
        jdbc.update("""
                INSERT INTO infra_number_rule VALUES (42,123,'共享 SOP','SOP',0,0,false),
                    (43,124,'默认规则','DEFAULT',0,0,false),
                    (44,124,'停用','DISABLED',1,0,false),
                    (45,123,'删除','DELETED',0,1,false),
                    (46,123,'采购','PURCHASE_ORDER',0,0,true),
                    (47,0,'平台规则','PLATFORM_RULE',0,0,false)
                """);
        var configuration = new Configuration(new Environment("kb-test", new JdbcTransactionFactory(), jdbc.getDataSource()));
        configuration.addMapper(NumberRuleMapper.class);
        try (var session = new SqlSessionFactoryBuilder().build(configuration).openSession()) {
            var mapper = session.getMapper(NumberRuleMapper.class);
            var sharedRule = new NumberRuleApi.SharedRule(42L, 123L, "共享 SOP", "SOP");
            assertEquals(Set.of(sharedRule, new NumberRuleApi.SharedRule(43L, 124L, "默认规则", "DEFAULT"),
                    new NumberRuleApi.SharedRule(47L, 0L, "平台规则", "PLATFORM_RULE")),
                    Set.copyOf(mapper.selectSharedRules()));
            assertEquals(sharedRule, mapper.selectSharedRule(42L));
            assertNull(mapper.selectSharedRule(44L));
            assertNull(mapper.selectSharedRule(45L));
            assertNull(mapper.selectSharedRule(46L));
        }
    }

    @Test
    void directlyPublishedAttachmentKeepsOneVersionAndOneNumber() throws Exception {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.INTERNAL, List.of(allActions(10)));
        tx.executeWithoutResult(status ->
                documents.numberRule(owner, space, new KbDocumentService.NumberRuleInput(null, "FILE-", 3, 1)));
        var attachment = documents.stage(owner, space, null, "资料.txt",
                new ByteArrayInputStream("附件正文".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var request = new KbDocumentService.Create(space, null, " 资料 ", UUID.randomUUID(),
                KbDocumentStore.DocumentType.FILE, null, attachment.id(), true);
        long id = tx.execute(status -> documents.create(owner, request));
        assertEquals(id, tx.execute(status -> documents.create(owner, request)).longValue());
        var published = documents.get(owner, id);
        assertEquals("资料", published.node().title());
        assertNotNull(published.publishedAt());
        assertEquals("FILE-001", published.number());
        assertEquals(1L, published.versionNo());
        assertEquals(List.of(1L), documents.versions(owner, id).stream().map(KbDocumentStore.VersionHeader::versionNo).toList());
        assertEquals(attachment.id(), documents.readAttachment(owner, id, 1L, true).id());

        var replacement = documents.stage(owner, space, null, "新资料.txt",
                new ByteArrayInputStream("修改后的附件".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var base = documents.draft(owner, id);
        tx.execute(status -> documents.update(owner, id,
                new KbDocumentService.Update(1L, "资料更新", null, replacement.id(), false, base.revision(), null)));
        assertEquals(attachment.id(), documents.get(owner, id).attachment().id());
        assertEquals(replacement.id(), documents.draft(owner, id).attachment().id());
        assertEquals(1, documents.versions(owner, id).size());
        var draft = documents.draft(owner, id);
        assertEquals(2L, tx.execute(status -> documents.update(owner, id,
                new KbDocumentService.Update(1L, draft.title(), null, draft.attachment().id(), true, draft.revision(), null))).longValue());
        assertEquals(replacement.id(), documents.get(owner, id).attachment().id());
        assertEquals("FILE-001", documents.get(owner, id).number());
        assertEquals(List.of(2L, 1L), documents.versions(owner, id).stream().map(KbDocumentStore.VersionHeader::versionNo).toList());
    }

    @Test
    void keepsOneWorkingDraftAndPublishesItsContentWithoutReusingAStaleRevision() throws Exception {
        Principal owner = identity.resolve(10);
        Principal reader = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), grant(SubjectType.USER, 20, false)));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null,
                "草稿", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "草稿正文", null, false)));
        var first = documents.draft(owner, id);
        assertEquals(0, first.versionNo());
        assertTrue(documents.versions(owner, id).isEmpty());
        tx.execute(status -> documents.update(owner, id, new KbDocumentService.Update(
                0, "更新草稿", "最新版", null, false, first.revision(), null)));
        assertEquals(409, assertThrows(ServiceException.class, () -> tx.execute(status -> documents.update(owner, id,
                new KbDocumentService.Update(0, "过期草稿", "冲突", null, false, first.revision(), null)))).getCode());
        var saved = documents.draft(owner, id);
        assertEquals(first.id(), saved.id());
        assertEquals(1L, tx.execute(status -> documents.update(owner, id, new KbDocumentService.Update(
                0, saved.title(), saved.body(), null, true, saved.revision(), null))).longValue());
        var published = documents.draft(owner, id);
        assertNull(published.id());
        tx.execute(status -> documents.update(owner, id, new KbDocumentService.Update(
                1, "待发布标题", "待发布正文", null, false, published.revision(),
                new KbDocumentService.DraftMetadata(java.util.Map.of(), List.of("待发布标签")))));
        assertEquals("最新版", documents.get(reader, id).body());
        assertEquals("更新草稿", documents.get(reader, id).node().title());
        assertTrue(attributes.metadata(reader, id).labels().isEmpty());
        assertThrows(ServiceException.class, () -> documents.version(reader, id, 0));
        assertEquals(1, documents.versions(owner, id).size());
        var pending = documents.draft(owner, id);
        assertEquals(2L, tx.execute(status -> documents.update(owner, id, new KbDocumentService.Update(
                1, pending.title(), pending.body(), null, true, pending.revision(), null))).longValue());
        assertEquals("待发布正文", documents.get(reader, id).body());
        assertEquals(List.of("待发布标签"), attributes.metadata(reader, id).labels());
        var current = documents.draft(owner, id);
        assertEquals(2L, tx.execute(status -> documents.restore(owner, id, 1, 2, current.revision())).longValue());
        assertEquals("最新版", documents.draft(owner, id).body());
        assertEquals("待发布正文", documents.get(reader, id).body());
    }

    @Test
    void migratesUnpublishedHistoryAndKeepsItsImagesAndPublishedKeys() throws Exception {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.INTERNAL, List.of(allActions(10)));
        byte[] pixel = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aCNsAAAAASUVORK5CYII=");
        var image = documents.stage(owner, space, null, "像素.png", new ByteArrayInputStream(pixel));
        String body = "![旧草稿图片](kb:" + image.id() + ")";
        long legacy = tx.execute(status -> documents.createForArchive(owner, new KbDocumentService.Create(space, null,
                "旧草稿", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, body, null, false)));
        tx.executeWithoutResult(status -> documents.appendArchiveVersion(owner, legacy,
                new KbDocumentService.Update(1, "旧草稿更新", body, null, false)));
        long published = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null,
                "已发布", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "正式正文", null, true)));
        var sql = Files.readString(Path.of("../sql/postgresql/增量/2026-12-09-kb-document-draft.sql"));
        jdbc.execute(sql);
        jdbc.execute(sql);
        var draft = documents.draft(owner, legacy);
        assertEquals(0, draft.versionNo());
        assertEquals("旧草稿更新", draft.title());
        assertEquals(List.of(-2L, -1L),
                documents.legacyDrafts(owner, legacy).stream().map(KbDocumentStore.VersionHeader::versionNo).toList());
        assertEquals(image.id(), documents.readImage(owner, legacy, -1, image.id()).id());
        assertEquals(image.id(), documents.readImage(owner, legacy, 0, image.id()).id());
        assertEquals("正式正文", documents.version(owner, published, 1).body());
        assertEquals(1L, tx.execute(status -> documents.update(owner, legacy, new KbDocumentService.Update(
                0, draft.title(), draft.body(), null, true, draft.revision(), null))).longValue());
        assertEquals(2, documents.legacyDrafts(owner, legacy).size());
    }

    @Test
    void sharedRuleFollowsNearestFolderAcrossLibrariesAndUsesBindingTenant() {
        Principal owner = identity.resolve(10);
        long firstSpace = create(owner, group, 10, Visibility.INTERNAL, List.of(allActions(10)));
        long secondSpace = create(owner, group, 10, Visibility.INTERNAL, List.of(allActions(10)));
        long parent = folder(owner, secondSpace, null, "资料");
        long child = folder(owner, secondSpace, parent, "手册");
        var sharedRule = new NumberRuleApi.SharedRule(42L, 123L, "共享 SOP", "SOP");
        when(numberRules.listSharedRules()).thenReturn(List.of(sharedRule));
        when(numberRules.findSharedRule(42L)).thenReturn(sharedRule);
        when(numberRules.findSharedRule(43L))
                .thenReturn(new NumberRuleApi.SharedRule(43L, 124L, "默认规则", "DEFAULT"));
        var sequence = new java.util.concurrent.atomic.AtomicInteger();
        when(numberRules.issue(org.mockito.ArgumentMatchers.eq(42L),
                org.mockito.ArgumentMatchers.eq("KB_DOCUMENT"), anyLong())).thenAnswer(call -> {
                    assertEquals(123L, TenantContextHolder.getRequiredTenantId().longValue());
                    return "SOP-00" + sequence.incrementAndGet();
                });
        TenantUtils.execute(124L, () -> tx.executeWithoutResult(status -> {
            assertEquals(List.of(sharedRule), documents.sharedNumberRuleOptions(owner, firstSpace));
            documents.bindSharedNumberRule(owner, firstSpace, new KbDocumentService.SharedNumberRuleInput(null, 42L));
            documents.bindSharedNumberRule(owner, secondSpace, new KbDocumentService.SharedNumberRuleInput(null, 43L));
            documents.bindSharedNumberRule(owner, secondSpace, new KbDocumentService.SharedNumberRuleInput(parent, 42L));
        }));
        long first = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(firstSpace, null,
                "第一份文档", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "正文", null, true)));
        long second = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(secondSpace, child,
                "第二份文档", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "正文", null, true)));
        assertEquals("SOP-001", documents.get(owner, first).number());
        assertEquals("SOP-002", documents.get(owner, second).number());
    }

    @Test
    void oneHundredConcurrentNumberReservationsAreUnique() throws Exception {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.INTERNAL, List.of(allActions(10)));
        tx.executeWithoutResult(status -> documents.numberRule(owner, space,
                new KbDocumentService.NumberRuleInput(null, "PAR-", 4, 1)));
        var workers = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Long>> reservations = java.util.stream.IntStream.range(0, 100)
                    .mapToObj(index -> (Callable<Long>) () -> tx.execute(status -> documentStore.issue(space, null).nextNumber()))
                    .toList();
            Set<Long> issued = new HashSet<>();
            for (var result : workers.invokeAll(reservations)) {
                issued.add(result.get());
            }
            assertEquals(100, issued.size());
            assertTrue(issued.containsAll(Set.of(1L, 100L)));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void inheritedItemsFollowTargetAndExplicitItemsRemainRestricted() {
        Principal owner = identity.resolve(10);
        Principal sh = identity.resolve(20);
        Principal nb = identity.resolve(30);
        long space = create(owner, group, 10, Visibility.INTERNAL, List.of(allActions(10), allActions(20)));
        long customized = folder(owner, space, null, "独立权限一次保存");
        tx.executeWithoutResult(status -> nodes.updateAcl(owner, customized,
                new KbNodeService.UpdateAcl(1, KbNodeStore.AclMode.EXPLICIT, List.of(allActions(10)), true)));
        assertEquals(customized, nodes.get(nb, customized).id());
        tx.executeWithoutResult(status -> nodes.updateAcl(owner, customized,
                new KbNodeService.UpdateAcl(2, KbNodeStore.AclMode.EXPLICIT, List.of(allActions(10)), false)));
        assertEquals(404, assertThrows(ServiceException.class, () -> nodes.get(nb, customized)).getCode());
        long restricted = folder(owner, space, null, "受限目录");
        long inherited = folder(owner, space, null, "继承目录");
        long explicit = folder(owner, space, null, "显式目录");
        long descendant = folder(owner, space, inherited, "下级一");
        for (int index = 2; index <= 5; index++) {
            descendant = folder(owner, space, descendant, "下级 " + index);
        }
        long deep = descendant;
        var config = List.of(allActions(10), grant(SubjectType.USER, 20, false));
        tx.executeWithoutResult(status -> nodes.updateAcl(owner, explicit,
                new KbNodeService.UpdateAcl(1, KbNodeStore.AclMode.EXPLICIT, config)));
        tx.executeWithoutResult(status -> nodes.updateAcl(owner, restricted,
                new KbNodeService.UpdateAcl(1, KbNodeStore.AclMode.EXPLICIT, List.of(allActions(10)))));
        assertEquals(deep, nodes.get(sh, deep).id());
        assertEquals(404, assertThrows(ServiceException.class, () -> nodes.get(nb, explicit)).getCode());
        tx.executeWithoutResult(status -> nodes.move(owner, inherited, new KbNodeService.Move(1, space, restricted)));
        assertEquals(404, assertThrows(ServiceException.class, () -> nodes.get(sh, deep)).getCode());
        assertEquals(deep, nodes.get(owner, deep).id());
        long open = folder(owner, space, null, "公开目录");
        tx.executeWithoutResult(status -> nodes.move(owner, explicit, new KbNodeService.Move(2, space, open)));
        assertEquals(explicit, nodes.get(sh, explicit).id());
        assertEquals(404, assertThrows(ServiceException.class, () -> nodes.get(nb, explicit)).getCode());
        tx.executeWithoutResult(status -> nodes.updateAcl(owner, explicit,
                new KbNodeService.UpdateAcl(3, KbNodeStore.AclMode.INHERIT, null)));
        assertEquals(explicit, nodes.get(nb, explicit).id());
        tx.executeWithoutResult(status -> nodes.updateAcl(owner, explicit,
                new KbNodeService.UpdateAcl(4, KbNodeStore.AclMode.EXPLICIT, null)));
        assertEquals(explicit, nodes.get(nb, explicit).id());
        assertEquals(KbNodeStore.AclMode.EXPLICIT, nodes.get(owner, explicit).aclMode());
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(status ->
                nodes.move(owner, restricted, new KbNodeService.Move(2, space, deep))));

        long secondGroupSpace = create(owner, group, 10, Visibility.INTERNAL, List.of(allActions(10), allActions(20)));
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(status ->
                nodes.move(sh, open, new KbNodeService.Move(1, secondGroupSpace, null))));
        long shSpace = create(sh, shanghai, 20, Visibility.INTERNAL, List.of(allActions(10), allActions(20)));
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(status ->
                nodes.move(owner, open, new KbNodeService.Move(1, shSpace, null))));
        tx.executeWithoutResult(status -> nodes.move(owner, open, new KbNodeService.Move(1, secondGroupSpace, null)));
        assertEquals(secondGroupSpace, nodes.get(owner, explicit).spaceId());
    }

    @Test
    void deletingSpaceBlocksAccessAndRestoringPreservesContentsAndRecycleBatches() {
        Principal owner = identity.resolve(10);
        Principal reader = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long document = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(
                space, null, "整库回收测试", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "# 正文", null, true)));
        long recycled = folder(owner, space, null, "previously deleted");
        tx.executeWithoutResult(status -> nodes.recycle(owner, recycled, nodes.get(owner, recycled).revision()));
        var share = tx.execute(status -> shares.create(owner, document, new KbShareService.Create(
                KbShareService.Scope.PUBLIC, Instant.now().plusSeconds(600), null, List.of())));
        search.consume();
        var query = new KbSearchService.Query(null, "整库回收测试", null, null, null, null, 1, 10);
        assertEquals(List.of(document), search.search(reader, query).getList().stream()
                .map(KbSearchService.Result::id).toList());
        var before = service.get(owner, space);
        var removal = new KbSpaceService.DeleteSpace(before.revision(), before.name());
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(
                status -> service.deleteSpace(reader, space, removal)));
        tx.executeWithoutResult(status -> service.deleteSpace(owner, space, removal));
        assertFalse(service.readableSpaceIds(reader).contains(space));
        assertTrue(search.search(reader, query).getList().isEmpty());
        search.consume();
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM kb_search_entry WHERE node_id=?", Long.class, document));
        assertThrows(ServiceException.class, () -> documents.get(reader, document));
        assertThrows(ServiceException.class, () -> shares.read(share.token(), null, null));
        assertTrue(service.deletedSpaces(reader).isEmpty());
        var entry = service.deletedSpaces(owner).get(0);
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(
                status -> service.restoreSpace(reader, space, entry.revision())));
        tx.executeWithoutResult(status -> service.restoreSpace(owner, space, entry.revision()));

        search.consume();
        assertEquals(List.of(document), search.search(reader, query).getList().stream()
                .map(KbSearchService.Result::id).toList());
        assertEquals("整库回收测试", documents.get(reader, document).node().title());
        assertEquals("整库回收测试", shares.read(share.token(), null, null).title());
        assertEquals(recycled, recycle.list(owner, space, true).get(0).id());
    }

    @Test
    void purgingParentKeepsIndependentRecycleBatchRestorable() {
        long org = orgId("GROUP");
        Principal owner = identity.resolve(10);
        long space = create(owner, org, 10, Visibility.INTERNAL, List.of(allActions(10)));
        long parent = folder(owner, space, null, "parent");
        long independent = folder(owner, space, parent, "independent");
        long included = folder(owner, space, parent, "included");
        tx.executeWithoutResult(status -> nodes.recycle(owner, independent, nodes.get(owner, independent).revision()));
        tx.executeWithoutResult(status -> nodes.recycle(owner, parent, nodes.get(owner, parent).revision()));

        var parentBatch = recycle.list(owner, space, true).stream().filter(item -> item.id() == parent)
                .findFirst().orElseThrow();
        assertEquals(2, parentBatch.itemCount());
        tx.executeWithoutResult(status -> recycle.purge(owner, space, parent, parentBatch.revision()));

        var entry = recycle.list(owner, space, true).get(0);
        assertEquals(independent, entry.id());
        assertTrue(entry.originalParentPurged());
        assertThrows(ServiceException.class, () -> nodes.get(owner, included));
        tx.executeWithoutResult(status -> recycle.restore(owner, independent,
                new KbRecycleService.Restore(space, null, entry.revision())));
        assertEquals(independent, nodes.get(owner, independent).id());
    }

    @Test
    void deletingUserCanRestoreOriginalLocationWithoutRecycleMaintenancePermission() {
        Principal owner = identity.resolve(10);
        Principal editor = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.INTERNAL, List.of(allActions(10), allActions(20)));
        long parent = folder(owner, space, null, "parent");
        long child = folder(editor, space, parent, "child");
        long other = folder(owner, space, null, "other");
        tx.executeWithoutResult(status -> nodes.recycle(owner, other, nodes.get(owner, other).revision()));
        long revision = nodes.get(editor, child).revision();
        var impact = nodes.recycleImpact(editor, child, revision);
        assertEquals(1, impact.folders());
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(
                status -> nodes.recycle(editor, child, revision, 2)));
        tx.executeWithoutResult(status -> nodes.recycle(editor, child, revision, 1));

        var items = recycle.list(editor, space, false);
        assertEquals(List.of(child), items.stream().map(KbRecycleService.Item::id).toList());
        var entry = items.get(0);
        assertTrue(entry.canRestore());
        assertFalse(entry.canPurge());
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(status -> recycle.restore(editor, child,
                new KbRecycleService.Restore(space, null, entry.revision()))));
        tx.executeWithoutResult(status -> recycle.restore(editor, child,
                new KbRecycleService.Restore(space, parent, entry.revision())));
        assertEquals(parent, nodes.get(editor, child).parentId());
    }

    @Test
    void archiveRestoresManualOrderAndKeepsExistingTargetOrder() throws Exception {
        Principal owner = identity.resolve(10);
        long source = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        long destination = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        folder(owner, destination, null, "目标已有目录");
        long a = folder(owner, source, null, "A");
        long b = folder(owner, source, null, "B");
        long first = folder(owner, source, b, "第一");
        long second = folder(owner, source, b, "第二");
        tx.executeWithoutResult(status -> {
            nodes.reorder(owner, b, new KbNodeService.Reorder(nodes.get(owner, b).revision(), a, true));
            nodes.reorder(owner, second, new KbNodeService.Reorder(nodes.get(owner, second).revision(), first, true));
        });
        Path archive = privateFiles.resolve("ordered-archive.zip");
        archives.export(owner, source, false, archive);
        tx.execute(status -> {
            try (var input = Files.newInputStream(archive)) {
                return archives.importArchive(owner, destination, null, input);
            } catch (java.io.IOException exception) {
                throw new java.io.UncheckedIOException(exception);
            }
        });

        var imported = nodes.tree(owner, destination).nodes();
        assertEquals(List.of("目标已有目录", "B", "A"), imported.stream()
                .filter(node -> node.parentId() == null).map(KbNodeService.NodeView::title).toList());
        long importedB = imported.stream().filter(node -> node.title().equals("B")).findFirst().orElseThrow().id();
        assertEquals(List.of("第二", "第一"), imported.stream()
                .filter(node -> java.util.Objects.equals(node.parentId(), importedB))
                .map(KbNodeService.NodeView::title).toList());
    }

    @Test
    void reordersSiblingsAndKeepsParentUnchanged() {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10)));
        long a = folder(owner, space, null, "A");
        long b = folder(owner, space, null, "B");
        long child = folder(owner, space, a, "子目录");
        long revision = nodes.get(owner, b).revision();
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(status ->
                nodes.reorder(owner, b, new KbNodeService.Reorder(revision, child, true))));
        tx.executeWithoutResult(status -> nodes.reorder(owner, b, new KbNodeService.Reorder(revision, a, true)));
        assertEquals(List.of(b, a), nodes.tree(owner, space).nodes().stream()
                .filter(node -> node.parentId() == null).map(KbNodeService.NodeView::id).toList());
        assertEquals(a, nodes.get(owner, child).parentId().longValue());
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(status ->
                nodes.reorder(owner, b, new KbNodeService.Reorder(revision, a, false))));
    }

    private long folder(Principal actor, long space, Long parent, String title) {
        return tx.execute(status -> nodes.createFolder(actor,
                new KbNodeService.Create(space, parent, title, UUID.randomUUID())));
    }

    @Test
    void platformAdminCanManageAnotherOrganizationsLibraryWithoutMembership() {
        var owner = identity.resolve(20);
        long id = create(owner, shanghai, 20, Visibility.GRANTED, List.of(allActions(20)));
        var outsider = identity.resolve(30);
        var platform = new Principal(30, true, Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
        assertTrue(service.list(outsider).stream().noneMatch(space -> space.id() == id));
        assertTrue(service.list(platform).stream().anyMatch(space -> space.id() == id && space.canManage()));
        var space = service.get(platform, id);
        assertEquals(List.of(20L), service.administrators(platform, id));
        tx.executeWithoutResult(status -> service.update(platform, id,
                new KbSpaceService.Update(space.revision(), "平台修改", "", space.visibility())));
        var updated = service.get(platform, id);
        assertEquals("平台修改", updated.name());
        tx.executeWithoutResult(status -> service.deleteSpace(platform, id,
                new KbSpaceService.DeleteSpace(updated.revision(), updated.name())));
        var deleted = service.deletedSpaces(platform).stream().filter(item -> item.id() == id).findFirst().orElseThrow();
        assertTrue(service.deletedSpaces(outsider).isEmpty());
        tx.executeWithoutResult(status -> service.restoreSpace(platform, id, deleted.revision()));
        assertTrue(service.get(platform, id).canManage());
    }

    private KbSpaceService.GrantInput allActions(long userId) {
        return new KbSpaceService.GrantInput(SubjectType.USER, userId, false, EnumSet.allOf(Action.class), null);
    }

    @AfterEach
    void removeTestSchema() {
        if (pool != null) pool.close();
        if (bootstrap != null && schema != null && schema.matches("kb_m1_test_[0-9a-f]{32}")) {
            bootstrap.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    @Test
    void directoryRefreshLinksParentsAcrossBatchesAndPreservesOtherTenants() {
        var store = new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class));
        var departments = java.util.stream.LongStream.rangeClosed(1, 1001)
                .mapToObj(id -> new KbStore.SourceDepartment(id, id == 1001 ? null : 1001L, "dept-" + id))
                .toList();
        tx.executeWithoutResult(status -> {
            assertEquals(shanghai, store.bindDepartmentSource(123, shanghai));
            assertEquals(ningbo, store.bindDepartmentSource(124, ningbo));
            store.replaceSourceDepartments(124, ningbo, List.of(new KbStore.SourceDepartment(1, null, "nb")),
                    List.of(new KbStore.SourceAssignment(30, 1)));
            store.replaceSourceDepartments(123, shanghai, departments,
                    List.of(new KbStore.SourceAssignment(20, 1), new KbStore.SourceAssignment(30, 1)));
        });
        assertEquals(1000, jdbc.queryForObject("""
                SELECT count(*) FROM kb_department child JOIN kb_department parent ON child.parent_id=parent.id
                WHERE child.source_tenant_id=123 AND parent.source_tenant_id=123 AND parent.source_department_id=1001
                """, Integer.class));
        assertEquals(List.of(shanghai), jdbc.queryForList(
                "SELECT org_id FROM kb_department_member WHERE user_id=20", Long.class));
        assertEquals(List.of(ningbo), jdbc.queryForList(
                "SELECT org_id FROM kb_department_member WHERE user_id=30", Long.class));
    }

    @Test
    void configuresNewLibraryFromPlatformSetupThroughPublishedSearchAndRevocation() {
        AdminUserApi directory = mock(AdminUserApi.class);
        when(directory.getUser(anyLong())).thenAnswer(call -> new AdminUserRespDTO()
                .setId(call.getArgument(0)).setStatus(0));
        when(directory.getUserTenantId(90L)).thenReturn(1L);
        when(directory.getUserTenantId(91L)).thenReturn(123L);
        PermissionApi permissions = mock(PermissionApi.class);
        when(permissions.hasAnyRoles(90L, "super_admin")).thenReturn(true);
        when(permissions.hasAnyRoles(91L, "super_admin")).thenReturn(true);
        var platformIdentity = new KbIdentityService(new KbStore(sessionTemplate.getMapper(KbSpaceMapper.class)), directory, permissions);
        Principal platform = platformIdentity.resolve(90);
        assertTrue(platform.platformAdmin());
        Principal tenantAdmin = platformIdentity.resolve(91);
        assertFalse(tenantAdmin.platformAdmin());
        assertEquals(Set.of(group, shanghai, ningbo), service.creationOrganizations(platform).stream()
                .map(KbStore.Organization::id).collect(java.util.stream.Collectors.toSet()));

        Principal regularCreator = identity.resolve(40);
        assertTrue(regularCreator.administeredOrganizations().isEmpty());
        assertEquals(Set.of(group, shanghai, ningbo), service.creationOrganizations(regularCreator).stream()
                .map(KbStore.Organization::id).collect(java.util.stream.Collectors.toSet()));
        long ownLibrary = create(regularCreator, shanghai, 40, Visibility.ORGANIZATION, List.of());
        assertTrue(service.get(regularCreator, ownLibrary).canManage());
        assertThrows(ServiceException.class, () -> create(regularCreator, group, 10, Visibility.INTERNAL, List.of()));

        Principal maintainer = identity.resolve(20);
        Principal reader = identity.resolve(30);
        long space = create(platform, shanghai, 20, Visibility.GRANTED,
                List.of(allActions(30), grant(SubjectType.USER, 40, false)));
        assertTrue(service.get(platform, space).canManage());
        assertThrows(ServiceException.class, () -> service.get(tenantAdmin, space));
        long initialRevision = service.get(maintainer, space).revision();
        tx.executeWithoutResult(status -> service.replaceAdministrators(maintainer, space,
                new KbSpaceService.UpdateAdmins(initialRevision, List.of(20L, 40L))));
        assertTrue(service.get(identity.resolve(40), space).canManage());
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(status ->
                service.replaceAdministrators(maintainer, space,
                        new KbSpaceService.UpdateAdmins(service.get(maintainer, space).revision(), List.of(55L)))));
        tx.executeWithoutResult(status -> nodes.setDefaultAcl(maintainer, space, service.get(maintainer, space).revision(),
                List.of(grant(SubjectType.USER, 30, false)), false));

        long parent = folder(maintainer, space, null, "发布目录");
        assertThrows(ServiceException.class, () -> folder(reader, space, null, "不允许新建"));
        long id = tx.execute(status -> documents.create(maintainer, new KbDocumentService.Create(space, parent,
                "跨租户验收", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "# 上线检查词", null, true)));
        assertEquals(id, documents.get(reader, id).node().id());
        assertEquals(id, documents.get(platform, id).node().id());
        assertThrows(ServiceException.class, () -> documents.get(tenantAdmin, id));
        search.consume();
        var query = new KbSearchService.Query(space, "上线检查词", null, null, null, null, 1, 10);
        assertEquals(List.of(id), search.search(reader, query).getList().stream().map(KbSearchService.Result::id).toList());

        tx.executeWithoutResult(status -> service.replaceGrants(maintainer, space,
                new KbSpaceService.UpdateGrants(service.get(maintainer, space).revision(), List.of())));
        assertEquals(0L, search.search(reader, query).getTotal().longValue());
        assertThrows(ServiceException.class, () -> documents.get(reader, id));

        long revision = service.get(maintainer, space).revision();
        var recovery = new KbSpaceService.UpdateAdmins(revision, List.of(20L));
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(status ->
                service.recoverAdministrators(platform, space, recovery)));
        jdbc.update("DELETE FROM kb_space_admin WHERE space_id=?", space);
        tx.executeWithoutResult(status -> service.recoverAdministrators(platform, space, recovery));
        assertTrue(service.get(maintainer, space).canManage());
        assertTrue(service.get(platform, space).canManage());
        assertThrows(ServiceException.class, () -> service.get(tenantAdmin, space));
    }

    @Test
    void companyVisibilityAndAdministratorsWorkAcrossTenantDirectories() {
        Principal owner = identity.resolve(10);
        Principal outsideDirectory = identity.resolve(55);
        assertTrue(outsideDirectory.organizations().isEmpty());
        long space = create(owner, group, 10, Visibility.INTERNAL, List.of());

        long parent = folder(owner, space, null, "项目资料");
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, parent,
                "公司制度", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "# 全公司可读", null, true)));
        assertEquals(id, documents.get(outsideDirectory, id).node().id());
        assertFalse(nodes.tree(outsideDirectory, space).rootActions().contains(Action.UPLOAD));

        tx.executeWithoutResult(status -> nodes.setDefaultAcl(owner, space, service.get(owner, space).revision(),
                List.of(allActions(10)), false));
        assertEquals(id, documents.get(outsideDirectory, id).node().id());

        tx.executeWithoutResult(status -> nodes.updateAcl(owner, parent, new KbNodeService.UpdateAcl(
                nodes.get(owner, parent).revision(), KbNodeStore.AclMode.EXPLICIT, List.of(allActions(10)))));
        assertThrows(ServiceException.class, () -> documents.get(outsideDirectory, id));

        tx.executeWithoutResult(status -> service.replaceAdministrators(owner, space,
                new KbSpaceService.UpdateAdmins(service.get(owner, space).revision(), List.of(10L, 55L))));
        assertTrue(service.get(outsideDirectory, space).canManage());
        folder(outsideDirectory, space, null, "管理员维护目录");
        assertEquals(id, documents.get(outsideDirectory, id).node().id());
        assertTrue(nodes.visibleDocumentIds(outsideDirectory, space).contains(id));
        assertTrue(nodes.get(outsideDirectory, parent).actions().contains(Action.GRANT));
        assertFalse(nodes.visibleDocumentIds(identity.resolve(20), space).contains(id));
    }

    @Test
    void selectsCrossTenantAdministratorsFromDiscoveryGrants() {
        Principal owner = identity.resolve(10);
        var grants = List.of(grant(SubjectType.USER, 20, false), grant(SubjectType.USER, 30, false));
        var candidates = service.adminCandidates(owner, null, grants);
        assertTrue(candidates.test(20));
        assertTrue(candidates.test(30));
        assertFalse(candidates.test(40));
        assertThrows(ServiceException.class, () -> tx.execute(status -> service.create(owner,
                new KbSpaceService.Create(null, "管理员越界", "", Visibility.GRANTED,
                        UUID.randomUUID(), List.of(40L), grants, null, null, null))));
        long id = tx.execute(status -> service.create(owner,
                new KbSpaceService.Create(null, "跨租户共管", "", Visibility.GRANTED,
                        UUID.randomUUID(), List.of(20L, 30L), grants, null, null, null)));
        Principal shanghaiAdmin = identity.resolve(20);
        Principal ningboAdmin = identity.resolve(30);
        assertTrue(service.get(shanghaiAdmin, id).canManage());
        assertTrue(service.get(ningboAdmin, id).canManage());
        tx.executeWithoutResult(status -> service.replaceGrants(shanghaiAdmin, id,
                new KbSpaceService.UpdateGrants(service.get(shanghaiAdmin, id).revision(), List.of(grants.get(0)))));
        assertTrue(service.get(ningboAdmin, id).canManage());
        assertFalse(service.adminCandidates(shanghaiAdmin, id, List.of()).test(30));
    }

    @Test
    void discoversFourSpacesAndRevokesImmediately() {
        Principal admin = identity.resolve(10);
        Principal sh = identity.resolve(20);
        Principal nb = identity.resolve(30);
        long publicSpace = create(admin, group, 10, Visibility.INTERNAL, List.of());
        long hr = create(admin, group, 20, Visibility.GRANTED, List.of(grant(SubjectType.USER, 20, false)));
        long shPrivate = create(sh, shanghai, 20, Visibility.ORGANIZATION, List.of(grant(SubjectType.ORG, shanghai, false)));
        long nbPrivate = create(nb, ningbo, 30, Visibility.ORGANIZATION, List.of(grant(SubjectType.ORG, ningbo, false)));

        assertEquals(Set.of(publicSpace, hr, shPrivate), service.readableSpaceIds(sh));
        assertEquals(Set.of(publicSpace, nbPrivate), service.readableSpaceIds(nb));
        assertEquals(Set.of(publicSpace, shPrivate, nbPrivate), service.readableSpaceIds(identity.resolve(40)));
        assertEquals(404, assertThrows(ServiceException.class, () -> service.get(nb, shPrivate)).getCode());
        assertEquals(404, assertThrows(ServiceException.class, () -> service.get(sh, nbPrivate)).getCode());
        assertFalse(service.get(sh, publicSpace).actions().contains(Action.DOWNLOAD));

        long shared = create(admin, group, 10, Visibility.GRANTED, List.of(grant(SubjectType.ORG, shanghai, false)));
        assertTrue(service.readableSpaceIds(sh).contains(shared));
        tx.executeWithoutResult(status -> service.replaceGrants(admin, shared, new KbSpaceService.UpdateGrants(1, List.of())));
        assertFalse(service.readableSpaceIds(sh).contains(shared));
        assertEquals(404, assertThrows(ServiceException.class, () -> service.get(sh, shared)).getCode());
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(status ->
                service.replaceAdministrators(sh, hr, new KbSpaceService.UpdateAdmins(1, List.of()))));
        assertEquals(List.of(20L), service.administrators(sh, hr));
    }

    @Test
    void matchesDepartmentsByIdentityAndIncludesAncestorsOnlyWhenRequested() {
        long root = department(shanghai, 123, 100, null);
        long child = department(shanghai, 123, 101, root);
        long other = department(ningbo, 124, 101, null);
        jdbc.update("INSERT INTO kb_department_member VALUES (?,?,?),(?,?,?)", child, shanghai, 20L, other, ningbo, 30L);
        Principal creator = identity.resolve(10);
        long exact = create(creator, group, 10, Visibility.GRANTED, List.of(grant(SubjectType.DEPT, root, false)));
        long descendants = create(creator, group, 10, Visibility.GRANTED, List.of(grant(SubjectType.DEPT, root, true)));
        assertEquals(Set.of(descendants), service.readableSpaceIds(identity.resolve(20)));
        assertEquals(Set.of(), service.readableSpaceIds(identity.resolve(30)));
        jdbc.update("UPDATE kb_org_member SET expires_at=? WHERE org_id=? AND user_id=?",
                Timestamp.from(Instant.now().minusSeconds(1)), shanghai, 20L);
        assertEquals(Set.of(), service.readableSpaceIds(identity.resolve(20)));
        assertTrue(service.readableSpaceIds(creator).contains(exact));
    }

    private long create(Principal actor, long org, long admin, Visibility visibility, List<KbSpaceService.GrantInput> grants) {
        var input = new KbSpaceService.Create(org, "M1 test", "", visibility, UUID.randomUUID(), List.of(admin), grants);
        Long id = tx.execute(status -> service.create(actor, input));
        assertEquals(id, tx.execute(status -> service.create(actor, input)));
        return id;
    }

    private KbSpaceService.GrantInput grant(SubjectType type, long id, boolean descendants) {
        return new KbSpaceService.GrantInput(type, id, descendants, EnumSet.of(Action.DISCOVER, Action.VIEW), null);
    }

    private long orgId(String code) {
        return jdbc.queryForObject("SELECT id FROM kb_org WHERE code=?", Long.class, code);
    }

    private long department(long org, long tenant, long source, Long parent) {
        return jdbc.queryForObject("""
                INSERT INTO kb_department(org_id,source_tenant_id,source_department_id,parent_id,name)
                VALUES (?,?,?,?, '人事') RETURNING id
                """, Long.class, org, tenant, source, parent);
    }
}
