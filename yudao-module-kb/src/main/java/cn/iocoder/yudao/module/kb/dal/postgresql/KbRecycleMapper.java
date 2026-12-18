package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.operation.KbRecycleService.Batch;
import cn.iocoder.yudao.module.kb.operation.KbRecycleService.BatchEntry;
import cn.iocoder.yudao.module.kb.operation.KbRecycleService.Expired;
import cn.iocoder.yudao.module.kb.operation.KbRecycleService.PreviewTarget;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbRecycleMapper {

    List<Batch> list(@Param("spaceId") long spaceId);

    List<BatchEntry> entries(@Param("spaceId") long spaceId, @Param("id") long id);

    PreviewTarget resolveOfficePreview(@Param("nodeId") long nodeId, @Param("revision") long revision);

    Long officeRevision(@Param("nodeId") long nodeId,
                              @Param("spaceId") long spaceId,
                              @Param("batchId") long batchId);

    int setParent(@Param("targetParentId") Long targetParentId, @Param("id") long id);

    int restore(@Param("spaceId") long spaceId, @Param("id") long id);

    List<Expired> expired();

    int queueExpiredFiles();

    List<String> cleanupFiles();

    int finishCleanup(@Param("id") UUID id);

    int retryCleanup(@Param("id") UUID id);

    List<Long> recycledBatch(@Param("spaceId") long spaceId, @Param("rootId") long rootId);

    int detachChildren(@Param("spaceId") long spaceId, @Param("ids") Collection<Long> ids);

    int queueAttachments(@Param("ids") Collection<Long> ids);

    int clearNumberRules(@Param("ids") Collection<Long> ids);

    int clearReminders(@Param("ids") Collection<Long> ids);

    int clearReviewRules(@Param("ids") Collection<Long> ids);

    int deleteNodes(@Param("ids") Collection<Long> ids);

    int deleteOrphanFiles();

    Batch requireRoot(@Param("spaceId") long spaceId, @Param("id") long id, @Param("revision") long revision);

    Boolean isMember(@Param("spaceId") long spaceId, @Param("batchId") long batchId, @Param("nodeId") long nodeId);

    Boolean isCurrentRoot(@Param("id") long id, @Param("revision") long revision);
}
