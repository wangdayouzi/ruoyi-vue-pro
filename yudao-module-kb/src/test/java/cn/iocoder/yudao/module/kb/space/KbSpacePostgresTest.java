package cn.iocoder.yudao.module.kb.space;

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
import cn.iocoder.yudao.module.kb.search.KbSearchService;
import cn.iocoder.yudao.module.kb.search.KbSearchIndex;
import cn.iocoder.yudao.module.kb.content.KbDocumentService;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore;
import cn.iocoder.yudao.module.kb.content.KbPrivateFiles;
import cn.iocoder.yudao.module.kb.content.KbOfficePreview;
import com.fasterxml.jackson.databind.ObjectMapper;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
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
import cn.iocoder.yudao.module.kb.controller.admin.space.KbSpaceController;
import cn.iocoder.yudao.module.kb.controller.admin.space.KbSpaceGroupController;
import cn.iocoder.yudao.module.kb.controller.admin.org.KbSubjectController;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.module.system.api.permission.PermissionApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.HashSet;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/** Covers the actual PostgreSQL schema and service queries within an isolated test schema. */
@EnabledIfEnvironmentVariable(named = "KB_TEST_PG_URL", matches = "jdbc:postgresql://(?:localhost|127\\.0\\.0\\.1):.*")
class KbSpacePostgresTest {

    private JdbcTemplate bootstrap;
    private JdbcTemplate jdbc;
    private String schema;
    private KbIdentityService identity;
    private KbSpaceService service;
    private KbNodeService nodes;
    private KbDocumentService documents;
    private KbDocumentStore documentStore;
    private KbAttributeService attributes;
    private KbReviewService reviews;
    private KbSearchService search;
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
        var dataSource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
                user, password);
        jdbc = new JdbcTemplate(dataSource);
        String migration = Files.readString(Path.of("../sql/postgresql/增量/2026-11-30-kb-m1.sql"));
        jdbc.execute(migration);
        jdbc.execute(migration);
        var nodeSql = Files.readString(Path.of("../sql/postgresql/增量/2026-11-30-kb-m2.sql"));
        jdbc.execute(nodeSql);
        jdbc.execute(nodeSql);
        var documentSql = Files.readString(Path.of("../sql/postgresql/增量/2026-11-30-kb-m3.sql"));
        jdbc.execute(documentSql);
        jdbc.execute(documentSql);
        var metadataSql = Files.readString(Path.of("../sql/postgresql/增量/2026-11-30-kb-m4.sql"));
        var operationsSql = Files.readString(Path.of("../sql/postgresql/增量/2026-11-30-kb-m5.sql"));
        jdbc.execute(metadataSql);
        jdbc.execute(metadataSql);
        jdbc.execute(operationsSql);
        jdbc.execute(operationsSql);
        var personalSql = Files.readString(Path.of("../sql/postgresql/增量/2026-12-01-kb-workspace-personal.sql"));
        jdbc.execute(personalSql);
        jdbc.execute(personalSql);
        var templateSql = Files.readString(Path.of("../sql/postgresql/增量/2026-12-01-kb-workspace-template.sql"));
        jdbc.execute(templateSql);
        jdbc.execute(templateSql);
        tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        KbStore store = new KbStore(jdbc);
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
        service = new KbSpaceService(store, identity);
        var nodeStore = new KbNodeStore(jdbc, new NamedParameterJdbcTemplate(jdbc));
        nodes = new KbNodeService(nodeStore, store, service);
        documentStore = new KbDocumentStore(jdbc);
        attributes = new KbAttributeService(jdbc, new ObjectMapper(), nodes, service, store, identity);
        documents = new KbDocumentService(documentStore, nodeStore, nodes, store, service, identity,
                new KbPrivateFiles(privateFiles.toString()), tx, attributes);
        reviews = new KbReviewService(jdbc, nodes, nodeStore, documentStore, service, store, identity);
        search = new KbSearchService(jdbc, new NamedParameterJdbcTemplate(jdbc), tx, service, nodes, nodeStore,
                documentStore, new KbPrivateFiles(privateFiles.toString()), attributes, store, mock(KbSearchIndex.class));
        shares = new KbShareService(jdbc, store, nodeStore, nodes, documentStore, identity);
        recycle = new KbRecycleService(jdbc, new NamedParameterJdbcTemplate(jdbc),
                new KbPrivateFiles(privateFiles.toString()), nodes, service, store, tx);
        archives = new KbArchiveService(nodes, nodeStore, service, documents, documentStore,
                new KbPrivateFiles(privateFiles.toString()), store, new ObjectMapper(), attributes);
        interactions = new KbInteractionService(jdbc, nodes, store);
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
                "草稿协作", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "<p>未发布</p>", null, false)));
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
    void selectsMembersOnlyFromTheRequestedOrganizationAndCurrentDocumentAccess() {
        jdbc.execute("CREATE TABLE system_users(id bigint PRIMARY KEY,nickname text,status smallint,deleted smallint,tenant_id bigint)");
        jdbc.update("INSERT INTO system_users VALUES (20,'测试上海人员',0,0,123), (30,'测试宁波人员',0,0,124), (55,'测试接入人员',0,0,123)");
        jdbc.update("INSERT INTO kb_org_department_source(source_tenant_id,org_id) VALUES (123,?)", shanghai);
        AdminUserApi directory = mock(AdminUserApi.class);
        when(directory.getUser(55L)).thenReturn(new AdminUserRespDTO().setId(55L).setStatus(0));
        when(directory.getUserTenantId(55L)).thenReturn(123L);
        var tenantIdentity = new KbIdentityService(new KbStore(jdbc), directory, mock(PermissionApi.class));
        assertEquals(Set.of(shanghai), tenantIdentity.resolve(55L).organizations());
        when(directory.getUserTenantId(55L)).thenReturn(125L);
        assertTrue(tenantIdentity.resolve(55L).organizations().isEmpty());
        var owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null,
                "共享人员搜索", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "<p>内容</p>", null, true)));
        var subjects = new KbSubjectController(jdbc, new KbStore(jdbc), identity, service, nodes);
        try (var login = mockStatic(SecurityFrameworkUtils.class)) {
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(10L);
            var matches = subjects.search(KbSubjectController.Scope.SPACE, space, shanghai, SubjectType.USER, "测试");
            assertEquals(Set.of(20L, 55L), matches.getData().stream().map(KbSubjectController.Option::id)
                    .collect(java.util.stream.Collectors.toSet()));
            assertTrue(subjects.search(KbSubjectController.Scope.SHARE, id, ningbo, SubjectType.USER, "测试").getData().isEmpty());
            assertEquals(20, subjects.search(KbSubjectController.Scope.SHARE, id, shanghai,
                    SubjectType.USER, "20").getData().get(0).id());
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(30L);
            assertThrows(ServiceException.class,
                    () -> subjects.search(KbSubjectController.Scope.SPACE, space, shanghai, SubjectType.USER, "测试"));
        }
    }

    @Test
    void templatesCopyStructureWithoutContentOrAclAndGroupsDoNotExposeRevokedSpaces() {
        Principal owner = identity.resolve(10);
        long source = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long top = folder(owner, source, null, "模板一级");
        folder(owner, source, top, "模板二级");
        tx.executeWithoutResult(status -> {
            documents.create(owner, new KbDocumentService.Create(source, top, "源文档", UUID.randomUUID(),
                    KbDocumentStore.DocumentType.RICH_TEXT, "<p>源正文</p>", null, true));
            documents.numberRule(owner, source, new KbDocumentService.NumberRuleInput(top, "TMP-", 4, 88));
        });
        var template = new KbTemplateService(new KbTemplateStore(jdbc), service, new KbStore(jdbc), nodes,
                attributes, reviews, documents, new ObjectMapper());
        var groups = new KbSpaceGroupController(jdbc, identity, service, tx);
        try (var login = mockStatic(SecurityFrameworkUtils.class)) {
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(10L);
            long model = tx.execute(status ->
                    assertDoesNotThrow(() -> template.snapshot(owner, source, "流程模板")));
            var input = new KbSpaceService.Create(group, "模板副本", "", Visibility.GRANTED, UUID.randomUUID(),
                    List.of(10L), List.of(allActions(10)), KbStore.Cover.GREEN);
            long copy = tx.execute(status ->
                    assertDoesNotThrow(() -> template.createSpace(owner, model, input)));
            assertEquals(copy, tx.execute(status ->
                    assertDoesNotThrow(() -> template.createSpace(owner, model, input))).longValue());
            var folders = nodes.tree(owner, copy).nodes();
            assertEquals(2, folders.size());
            assertTrue(folders.stream().allMatch(node -> node.type() == KbNodeStore.NodeType.FOLDER));
            assertEquals(1, documents.numberRules(owner, copy).get(0).nextNumber());
            assertEquals(KbStore.Cover.GREEN, service.get(owner, copy).cover());
            assertThrows(ServiceException.class, () -> service.get(identity.resolve(20), copy));
            var starters = List.of(new KbTemplateService.Starter("模板文档", "<p>模板正文</p>"));
            long starterTemplate = tx.execute(status -> assertDoesNotThrow(() -> template.save(owner, group, null,
                    new KbTemplateService.Save("入门模板", "含预设文档", true, 1, KbStore.Cover.BLUE, starters))));
            assertEquals(starters, assertDoesNotThrow(() -> template.get(owner, group, starterTemplate)).documents());
            var newSpace = new KbSpaceService.Create(group, "含文档的库", "", Visibility.GRANTED, UUID.randomUUID(),
                    List.of(10L), List.of(allActions(10)));
            long starterCopy = tx.execute(status ->
                    assertDoesNotThrow(() -> template.createSpace(owner, starterTemplate, newSpace)));
            var starterNode = nodes.tree(owner, starterCopy).nodes().get(0);
            assertEquals("模板文档", starterNode.title());
            assertTrue(documents.get(owner, starterNode.id()).body().contains("模板正文"));
            tx.executeWithoutResult(status -> assertDoesNotThrow(() -> template.save(owner, group, starterTemplate,
                    new KbTemplateService.Save("入门模板", "", false, 1, KbStore.Cover.BLUE, starters))));
            assertTrue(template.list(owner, group, true).stream().noneMatch(item -> item.id() == starterTemplate));
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(20L);
            groups.save(null, new KbSpaceGroupController.Save("常用", Set.of(source)));
            assertEquals(List.of(source), groups.list().getData().get(0).spaceIds());
            tx.executeWithoutResult(status -> service.replaceGrants(owner, source,
                    new KbSpaceService.UpdateGrants(service.get(owner, source).revision(), List.of(allActions(10)))));
            assertTrue(groups.list().getData().get(0).spaceIds().isEmpty());
            login.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(10L);
            assertTrue(groups.list().getData().isEmpty());
        }
    }

    @Test
    void mapsAuthenticatedAndPublicControllersUnderAdminApi() {
        try (var context = new org.springframework.web.context.support.GenericWebApplicationContext()) {
            context.setServletContext(new org.springframework.mock.web.MockServletContext());
            context.getBeanFactory().registerSingleton("kbSpace", new KbSpaceController(service, identity, nodes));
            context.getBeanFactory().registerSingleton("kbShare", new KbShareController(shares, identity,
                    new KbPrivateFiles(privateFiles.toString()), mock(KbOfficePreview.class)));
            context.refresh();
            var mapping = new YudaoWebAutoConfiguration().webMvcRegistrations(new WebProperties())
                    .getRequestMappingHandlerMapping();
            mapping.setApplicationContext(context);
            mapping.afterPropertiesSet();
            var routes = mapping.getHandlerMethods().keySet().stream()
                    .flatMap(route -> route.getPatternValues().stream()).collect(java.util.stream.Collectors.toSet());
            assertTrue(routes.containsAll(Set.of("/admin-api/kb/space/list", "/admin-api/kb/share/read",
                    "/admin-api/kb/share/office-source")));
            assertFalse(routes.contains("/kb/share/read"));
        }
    }

    @Test
    void personalWorkspacePaginatesAcrossLibrariesAndFoldersAndRechecksRevocations() {
        var owner = identity.resolve(10);
        var reader = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long folder = folder(owner, space, null, "收藏目录");
        var personal = new KbPersonalService(new KbPersonalStore(jdbc), service, nodes);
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
                UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "<p>归档正文</p>", null, false)));
        tx.executeWithoutResult(status -> {
            attributes.update(owner, id, new KbAttributeService.Update(nodes.get(owner, id).revision(),
                    java.util.Map.of("site", "上海"), List.of("制度")));
            documents.update(owner, id, new KbDocumentService.Update(1, "归档制度", "<p>归档正文</p>", null, true));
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
        assertThrows(ServiceException.class, () -> archives.export(reader, source, true));
        byte[] zip = archives.export(owner, source, true);
        int imported = tx.execute(status -> {
            try {
                return archives.importArchive(owner, destination, null, new ByteArrayInputStream(zip));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        });
        assertEquals(1, imported);
        long copy = nodes.tree(owner, destination).nodes().get(0).id();
        assertEquals("上海", attributes.metadata(owner, copy).values().get("site"));
        assertEquals(List.of("制度"), attributes.metadata(owner, copy).labels());
        assertTrue(documents.get(owner, copy).body().contains("归档正文"));
        assertThrows(ServiceException.class, () -> interactions.get(reader, copy));
    }

    @Test
    void validatesMemberShareRevocationAndRecycleLifecycle() {
        Principal owner = identity.resolve(10);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null, "版本发布",
                UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT, "<p>内容</p>", null, true)));
        Instant expiry = Instant.now().plusSeconds(600);
        var member = tx.execute(status -> shares.create(owner, id,
                new KbShareService.Create(KbShareService.Scope.MEMBER, expiry, null, List.of(20L))));
        var publicShare = tx.execute(status -> shares.create(owner, id,
                new KbShareService.Create(KbShareService.Scope.PUBLIC, expiry, null, List.of())));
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
        tx.executeWithoutResult(status -> nodes.recycle(owner, id, nodes.get(owner, id).revision()));
        var recycled = recycle.list(owner, space).get(0);
        assertThrows(ServiceException.class, () -> shares.read(member.token(), null, 20L));
        tx.executeWithoutResult(status -> recycle.restore(owner, id,
                new KbRecycleService.Restore(space, null, recycled.revision())));
        assertEquals("版本发布", shares.read(member.token(), null, 20L).title());
        tx.executeWithoutResult(status -> nodes.recycle(owner, id, nodes.get(owner, id).revision()));
        var entry = recycle.list(owner, space).get(0);
        tx.executeWithoutResult(status -> recycle.purge(owner, space, id, entry.revision()));
        assertTrue(recycle.list(owner, space).isEmpty());
        assertThrows(ServiceException.class, () -> shares.read(member.token(), null, 20L));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KB_TEST_OPENSEARCH_URL", matches = "http://(?:localhost|127[.]0[.]0[.]1):[0-9]+")
    void recallsFromOpenSearchAndFiltersAttributesAndAccess() throws Exception {
        String endpoint = System.getenv("KB_TEST_OPENSEARCH_URL");
        String indexName = "kb-test-" + UUID.randomUUID();
        var config = new cn.iocoder.yudao.framework.opensearch.config.YudaoOpenSearchAutoConfiguration();
        try (var transport = config.openSearchTransport(java.net.URI.create(endpoint), "", "", "",
                java.time.Duration.ofSeconds(2), java.time.Duration.ofSeconds(10))) {
            var client = config.openSearchClient(transport);
            var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
            beans.addBean("client", client);
            var index = new KbSearchIndex(beans.getBeanProvider(
                    org.opensearch.client.opensearch.OpenSearchClient.class), indexName);
            try {
                var named = new NamedParameterJdbcTemplate(jdbc);
                var indexedSearch = new KbSearchService(jdbc, named, tx, service, nodes, new KbNodeStore(jdbc, named),
                        documentStore, new KbPrivateFiles(privateFiles.toString()), attributes, new KbStore(jdbc), index);
                Principal owner = identity.resolve(10);
                Principal reader = identity.resolve(20);
                long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
                attributes.saveDefinition(owner, space, new KbAttributeService.DefinitionInput("site", "站点",
                        KbAttributeService.Type.MULTISELECT, List.of("上海", "浦东", "宁波"), false, true, 0));
                long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, null,
                        "OpenSearch", UUID.randomUUID(), KbDocumentStore.DocumentType.RICH_TEXT,
                        "<p>索引检索词</p>", null, true)));
                long revision = attributes.metadata(owner, id).revision();
                tx.executeWithoutResult(status -> attributes.update(owner, id, new KbAttributeService.Update(
                        revision, java.util.Map.of("site", "[\"上海\",\"浦东\"]"), List.of())));
                indexedSearch.consume();
                client.indices().refresh(request -> request.index(indexName));
                assertEquals(List.of(id), index.search("索引检索词", Set.of(space)).stream()
                        .map(KbSearchIndex.Match::id).toList());
                assertTrue(index.search("索引检索词", Set.of(space + 1)).isEmpty());
                var json = new ObjectMapper();
                String filters = json.writeValueAsString(java.util.Map.of(
                        "site", json.writeValueAsString(List.of("浦东", "上海"))));
                var query = new KbSearchService.Query(space, "索引检索词", null, null, null, null, 1, 10,
                        null, null, null, null, filters);
                // Keep the projection identity for staleness checks, and make the SQL fallback miss this term.
                jdbc.update("UPDATE kb_search_entry SET searchable_text='database fallback differs' WHERE node_id=?", id);
                var rows = indexedSearch.search(reader, query).getList();
                assertEquals(List.of(id), rows.stream().map(KbSearchService.Result::id).toList());
                assertEquals("[\"上海\",\"浦东\"]", rows.get(0).attributes().get("site"));
                assertTrue(indexedSearch.search(reader, new KbSearchService.Query(
                        space, "索引检索词", null, "site", "宁波", null, 1, 10)).getList().isEmpty());
                tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                        new KbSpaceService.UpdateGrants(1, List.of(allActions(10)))));
                assertTrue(indexedSearch.search(reader, query).getList().isEmpty());
            } finally {
                if (client.indices().exists(request -> request.index(indexName)).value()) {
                    client.indices().delete(request -> request.index(indexName));
                }
            }
        }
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
                KbDocumentStore.DocumentType.RICH_TEXT, "<p>正文专用检索词</p>", null, false)));
        var publish = new KbDocumentService.Update(1, "制度", "<p>正文专用检索词</p>", null, true);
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
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM kb_review_reminder WHERE node_id=?", Integer.class, id));
        assertEquals(List.of(id), reviews.reminders(owner, space).stream().map(KbReviewService.Summary::nodeId).toList());
        assertTrue(reviews.reminders(reader, space).isEmpty());
        search.consume();
        var query = new KbSearchService.Query(space, "专用检索词", "制度", "site", "上海", "PENDING", 1, 10);
        assertEquals(List.of(id), search.search(reader, query).getList().stream().map(KbSearchService.Result::id).toList());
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
    }

    @Test
    void handlesPrivateAttachmentsPublicationVersionsAndRevocation() throws Exception {
        Principal owner = identity.resolve(10);
        Principal sh = identity.resolve(20);
        long space = create(owner, group, 10, Visibility.GRANTED, List.of(allActions(10), allActions(20)));
        long folder = folder(owner, space, null, "原始文件");
        tx.executeWithoutResult(status -> documents.numberRule(owner, space,
                new KbDocumentService.NumberRuleInput(folder, "SOP-", 3, 1)));
        var attachment = documents.stage(owner, space, folder, "policy.txt",
                new ByteArrayInputStream("This is a policy.".getBytes(StandardCharsets.UTF_8)));
        assertThrows(ServiceException.class, () -> tx.execute(status -> documents.create(sh,
                new KbDocumentService.Create(space, folder, "越权绑定", UUID.randomUUID(),
                        KbDocumentStore.DocumentType.FILE, null, attachment.id(), false))));
        long id = tx.execute(status -> documents.create(owner, new KbDocumentService.Create(space, folder,
                "原始文件", UUID.randomUUID(), KbDocumentStore.DocumentType.FILE, null, attachment.id(), false)));
        assertEquals(404, assertThrows(ServiceException.class, () -> documents.get(sh, id)).getCode());
        assertEquals(2L, tx.execute(status -> documents.update(owner, id,
                new KbDocumentService.Update(1, "已发布文件", null, null, true))).longValue());
        assertEquals("SOP-001", documents.get(sh, id).number());
        assertEquals(attachment.id(), documents.readAttachment(sh, id, 2, true).id());
        assertEquals(409, assertThrows(ServiceException.class, () -> tx.execute(status -> documents.update(owner, id,
                new KbDocumentService.Update(1, "冲突版本", null, null, false)))).getCode());
        assertEquals(3L, tx.execute(status -> documents.restore(owner, id, 1, 2)).longValue());
        assertEquals("原始文件", documents.get(sh, id).node().title());
        assertEquals("已发布文件", documents.version(sh, id, 2).title());
        tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                new KbSpaceService.UpdateGrants(1, List.of(allActions(10)))));
        assertEquals(404, assertThrows(ServiceException.class, () -> documents.readAttachment(sh, id, 2, true)).getCode());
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
        var response = preview.configuration(reader, id, 2);
        var config = (java.util.Map<?, ?>) response.get("config");
        var file = (java.util.Map<?, ?>) config.get("document");
        String ticket = ((String) file.get("url")).split("ticket=", 2)[1];
        assertEquals(staged.id(), preview.resolve(ticket).id());
        var shared = tx.execute(status -> shares.create(owner, id,
                new KbShareService.Create(KbShareService.Scope.PUBLIC, Instant.now().plusSeconds(600),
                        "访问码123", List.of())));
        assertThrows(ServiceException.class, () -> shares.preview(shared.token(), "错误码", null));
        var readAccess = shares.preview(shared.token(), "访问码123", null);
        var sharedResponse = preview.shareConfiguration(readAccess.shareId(), readAccess.version(), null, readAccess.attachment());
        var sharedConfig = (java.util.Map<?, ?>) sharedResponse.get("config");
        var sharedFile = (java.util.Map<?, ?>) sharedConfig.get("document");
        var sharedTicket = preview.shareTicket(((String) sharedFile.get("url")).split("ticket=", 2)[1]);
        assertEquals(staged.id(), shares.fromTicket(sharedTicket.resource(), sharedTicket.version(), null).id());
        tx.executeWithoutResult(status -> shares.revoke(owner, id, shared.id()));
        assertThrows(ServiceException.class, () -> shares.fromTicket(sharedTicket.resource(), sharedTicket.version(), null));
        tx.executeWithoutResult(status -> service.replaceGrants(owner, space,
                new KbSpaceService.UpdateGrants(1, List.of(allActions(10)))));
        assertEquals(404, assertThrows(ServiceException.class, () -> preview.resolve(ticket)).getCode());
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

    private long folder(Principal actor, long space, Long parent, String title) {
        return tx.execute(status -> nodes.createFolder(actor,
                new KbNodeService.Create(space, parent, title, UUID.randomUUID())));
    }

    private KbSpaceService.GrantInput allActions(long userId) {
        return new KbSpaceService.GrantInput(SubjectType.USER, userId, false, EnumSet.allOf(Action.class), null);
    }

    @AfterEach
    void removeTestSchema() {
        if (bootstrap != null && schema != null && schema.matches("kb_m1_test_[0-9a-f]{32}")) {
            bootstrap.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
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
