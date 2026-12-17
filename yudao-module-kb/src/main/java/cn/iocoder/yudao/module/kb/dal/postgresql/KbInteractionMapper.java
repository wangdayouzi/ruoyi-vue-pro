package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.interaction.KbInteractionService.Comment;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbInteractionMapper {

    List<Comment> comments(@Param("id") long id);

    Long likeCount(@Param("id") long id);

    Long addComment(@Param("id") long id,
                    @Param("parentId") Long parentId,
                    @Param("userId") long userId,
                    @Param("body") String body);

    Long commentOwner(@Param("id") long id, @Param("commentId") long commentId);

    int deleteComment(@Param("commentId") long commentId);

    int addLike(@Param("id") long id, @Param("userId") long userId);

    int removeLike(@Param("id") long id, @Param("userId") long userId);

    int markPersonal(@Param("id") long id, @Param("userId") long userId, @Param("kind") String kind);

    int unmarkPersonal(@Param("id") long id, @Param("userId") long userId, @Param("kind") String kind);

    List<Long> personal(@Param("userId") long userId, @Param("kind") String kind);

    Boolean isLiked(@Param("id") long id, @Param("userId") long userId);

    Boolean isFavorite(@Param("id") long id, @Param("userId") long userId);

    Boolean hasParent(@Param("id") long id, @Param("parentId") long parentId);
}
