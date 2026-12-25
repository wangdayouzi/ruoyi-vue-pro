package cn.iocoder.yudao.module.kb.search;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.indices.AnalyzeRequest;
import org.opensearch.client.opensearch.indices.AnalyzeResponse;
import org.opensearch.client.transport.OpenSearchTransport;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KbSearchWarmupTest {

    private final OpenSearchTransport transport = mock(OpenSearchTransport.class);

    private KbSearchIndex index() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("client", new OpenSearchClient(transport));
        return new KbSearchIndex(beans.getBeanProvider(OpenSearchClient.class), "kb-test");
    }

    @Test
    void warmsOnlyTheConfiguredAliasOnceWithoutReadingDocuments() throws IOException {
        when(transport.performRequest(isA(AnalyzeRequest.class), any(), any()))
                .thenReturn(AnalyzeResponse.of(response -> response.tokens(List.of())));
        var index = index();
        index.warmUp();
        index.warmUp();

        var search = ArgumentCaptor.forClass(SearchRequest.class);
        verify(transport).performRequest(search.capture(), any(), any());
        assertEquals(List.of("kb-test-active"), search.getValue().index());
        assertEquals(0, search.getValue().size());
        assertTrue(search.getValue().query().isMatchNone());
        assertNull(search.getValue().scroll());
        var analyze = ArgumentCaptor.forClass(AnalyzeRequest.class);
        verify(transport).performRequest(analyze.capture(), any(), any());
        assertEquals("kb-test-active", analyze.getValue().index());
        assertEquals("search_text_words", analyze.getValue().field());
    }

    @Test
    void skipsWarmupWithoutAClient() {
        var empty = new StaticListableBeanFactory();
        var unavailable = new KbSearchIndex(empty.getBeanProvider(OpenSearchClient.class), "kb-test");
        assertDoesNotThrow(unavailable::warmUp);
    }

    @Test
    void failedWarmupDoesNotBackOffNormalRequests() throws IOException {
        when(transport.performRequest(isA(SearchRequest.class), any(), any())).thenThrow(new IOException());
        when(transport.performRequest(isA(AnalyzeRequest.class), any(), any()))
                .thenReturn(AnalyzeResponse.of(response -> response.tokens(token -> token.token("测试")
                        .startOffset(0).endOffset(2).position(0).type("word"))));
        var index = index();
        assertDoesNotThrow(index::warmUp);
        assertEquals(List.of("测试"), index.analyzeWords("测试"));
    }
}
