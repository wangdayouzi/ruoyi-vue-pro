package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.interaction.KbPersonalStore.Entry;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbPersonalMapper {

    List<Entry> list(@Param("userId") long userId, @Param("kind") String kind);

    Boolean hasSpace(@Param("userId") long userId, @Param("kind") String kind, @Param("id") long id);

    int markSpace(@Param("userId") long userId, @Param("kind") String kind, @Param("id") long id);

    int unmarkSpace(@Param("userId") long userId, @Param("kind") String kind, @Param("id") long id);

    Boolean hasNode(@Param("userId") long userId, @Param("kind") String kind, @Param("id") long id);

    int markNode(@Param("userId") long userId, @Param("kind") String kind, @Param("id") long id);

    int unmarkNode(@Param("userId") long userId, @Param("kind") String kind, @Param("id") long id);
}
