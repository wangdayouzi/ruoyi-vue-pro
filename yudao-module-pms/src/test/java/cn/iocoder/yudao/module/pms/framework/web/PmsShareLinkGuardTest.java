package cn.iocoder.yudao.module.pms.framework.web;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.pms.dal.dataobject.kb.content.PmsKnowledgeDocumentDO;
import cn.iocoder.yudao.module.pms.service.kb.interaction.PmsKnowledgeDocumentShareService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.time.LocalDateTime;

import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.KNOWLEDGE_DOCUMENT_SHARE_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PmsShareLinkGuardTest {

    private final PmsKnowledgeDocumentDO document = new PmsKnowledgeDocumentDO();
    private final SingleConnectionDataSource db = new SingleConnectionDataSource("jdbc:h2:mem:", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(db);
    private PmsKnowledgeDocumentShareService service;

    @BeforeEach
    void setUp() {
        jdbc.execute("CREATE TABLE pms_knowledge_document_share (token VARCHAR(64) PRIMARY KEY)");
        var target = mock(PmsKnowledgeDocumentShareService.class);
        when(target.getDocumentByShareToken(anyString())).thenReturn(document);
        var proxy = new AspectJProxyFactory(target);
        proxy.addAspect(new PmsShareLinkGuard(jdbc));
        service = proxy.getProxy();
    }

    @org.junit.jupiter.api.AfterEach
    void close() {
        db.destroy();
    }

    @Test
    void originalTableSupportsNormalShares() {
        jdbc.update("INSERT INTO pms_knowledge_document_share (token) VALUES (?)", "original");
        assertSame(document, service.getDocumentByShareToken("original"));
    }

    @Test
    void historicalRestrictionsOnlyAffectTheMatchingShare() {
        jdbc.execute("ALTER TABLE pms_knowledge_document_share ADD access_code_hash VARCHAR(100)");
        jdbc.execute("ALTER TABLE pms_knowledge_document_share ADD expire_time TIMESTAMP");
        jdbc.update("INSERT INTO pms_knowledge_document_share VALUES ('protected', 'hash', NULL)");
        jdbc.update("INSERT INTO pms_knowledge_document_share VALUES ('expired', NULL, ?)", LocalDateTime.now().minusDays(1));
        jdbc.update("INSERT INTO pms_knowledge_document_share VALUES ('valid', NULL, ?)", LocalDateTime.now().plusDays(1));
        jdbc.update("INSERT INTO pms_knowledge_document_share VALUES ('permanent', NULL, NULL)");
        assertSame(document, service.getDocumentByShareToken("valid"));
        assertSame(document, service.getDocumentByShareToken("permanent"));
        for (String token : new String[]{"protected", "expired", "removed"}) {
            var error = assertThrows(ServiceException.class, () -> service.getDocumentByShareToken(token));
            assertEquals(KNOWLEDGE_DOCUMENT_SHARE_INVALID.getCode(), error.getCode());
        }
    }
}
