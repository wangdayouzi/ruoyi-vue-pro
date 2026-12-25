package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.node.KbNodeService.SearchScope;
import cn.iocoder.yudao.module.kb.search.KbSearchIndex.Entry;
import cn.iocoder.yudao.module.kb.search.KbSearchService.Child;
import cn.iocoder.yudao.module.kb.search.KbSearchService.Event;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbSearchMapper {

    record SearchRow(long id, long spaceId, String title, String number, long versionNo, String reviewStatus,
                     String type, long creatorUserId, OffsetDateTime updatedAt, String indexedText,
                     long matchCount, boolean wordMatch) {
    }

    List<String> searchLabels(@Param("scope") SearchScope scope);

    List<Child> children(@Param("scope") SearchScope scope, @Param("parentId") Long parentId,
                         @Param("afterId") long afterId, @Param("limit") int limit);

    Boolean tryLock();

    Long activeGeneration();

    List<Event> pendingEvents();

    Entry indexedEntry(@Param("generation") long generation, @Param("nodeId") long nodeId,
                       @Param("eventId") long eventId);

    int finishEvent(@Param("eventId") long eventId);

    int retryProjection(@Param("eventId") long eventId);

    int retryIndex(@Param("eventId") long eventId, @Param("seconds") int seconds);

    List<Entry> indexPage(@Param("generation") long generation, @Param("afterId") long afterId);

    Integer lockGeneration();

    Long previousGeneration();

    Long createGeneration();

    List<Long> publishedIds();

    Long projectedCount(@Param("generation") long generation);

    int activateGeneration(@Param("generation") long generation);

    int discardGenerations(@Param("generation") long generation, @Param("previous") long previous);

    int reindexSpace(@Param("spaceId") long spaceId);

    int deleteEntry(@Param("generation") long generation, @Param("id") long id, @Param("eventId") long eventId);

    int upsertEntry(@Param("generation") long generation,
                    @Param("id") long id,
                    @Param("spaceId") long spaceId,
                    @Param("eventId") long eventId,
                    @Param("versionNo") long versionNo,
                    @Param("normalizedText") String normalizedText);

    List<Long> outsideSubstring(@Param("scope") SearchScope scope, @Param("keyword") String keyword,
                                @Param("limit") int limit);

    List<SearchRow> candidates(Map<String, Object> params);

    Long countCandidates(Map<String, Object> params);
}
