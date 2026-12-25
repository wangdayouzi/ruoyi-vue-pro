package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Grant;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.Node;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbNodeMapper {

    Node find(@Param("id") long id);

    List<Node> ancestors(@Param("id") long id);

    List<KbGrantRow> pathGrants(@Param("ids") Collection<Long> ids);

    List<Long> configuredSpaces(@Param("spaces") Collection<Long> spaces);

    List<KbGrantRow> spaceDefaults(@Param("spaces") Collection<Long> spaces);

    List<KbGrantRow> explicitGrants(@Param("spaces") Collection<Long> spaces);

    List<Node> list(@Param("spaceId") long spaceId);

    List<KbGrantRow> listGrants(@Param("spaceId") long spaceId);

    List<Long> sharedDrafts(@Param("spaceId") long spaceId, @Param("userId") long userId);

    Boolean hasDefaults(@Param("spaceId") long spaceId);

    List<Grant> defaults(@Param("spaceId") long spaceId);

    Node findRequest(@Param("spaceId") long spaceId,
                           @Param("userId") long userId,
                           @Param("requestId") UUID requestId);

    Long insert(@Param("spaceId") long spaceId,
                @Param("parentId") Long parentId,
                @Param("type") String type,
                @Param("title") String title,
                @Param("userId") long userId,
                @Param("requestId") UUID requestId);

    int rename(@Param("title") String title, @Param("id") long id);

    int reorderSiblings(@Param("movedId") Long movedId, @Param("order") Collection<Long> order);

    int moveDescendants(@Param("spaceId") long spaceId, @Param("ids") Collection<Long> ids);

    int move(@Param("targetSpace") long targetSpace,
             @Param("targetParent") Long targetParent,
             @Param("id") long id);

    int recycle(@Param("rootId") long rootId, @Param("ids") Collection<Long> ids);

    int clearAcl(@Param("nodeId") long nodeId);

    int addAcl(@Param("nodeId") long nodeId, @Param("grants") Collection<Grant> grants);

    int updateAclMode(@Param("mode") String mode, @Param("nodeId") long nodeId);

    int clearDefaults(@Param("spaceId") long spaceId);

    int addDefaults(@Param("spaceId") long spaceId, @Param("grants") Collection<Grant> grants);

    int configureDefaults(@Param("spaceId") long spaceId, @Param("configured") boolean configured);
}
