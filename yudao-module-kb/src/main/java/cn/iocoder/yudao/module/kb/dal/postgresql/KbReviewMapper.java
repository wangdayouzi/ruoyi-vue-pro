package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.review.KbReviewService.Reminder;
import cn.iocoder.yudao.module.kb.review.KbReviewService.Review;
import cn.iocoder.yudao.module.kb.review.KbReviewService.Rule;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.util.List;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbReviewMapper {

    int saveRule(@Param("spaceId") long spaceId,
                 @Param("folderId") Long folderId,
                 @Param("intervalMonths") int intervalMonths,
                 @Param("remindDays") int remindDays,
                 @Param("enabled") boolean enabled,
                 @Param("reminderUserId") Long reminderUserId);

    int submit(@Param("nodeId") long nodeId,
               @Param("result") String result,
               @Param("remark") String remark,
               @Param("userId") long userId,
               @Param("reviewedOn") LocalDate reviewedOn);

    List<Long> reminderCandidates();

    int createReminder(@Param("nodeId") long nodeId,
                       @Param("ruleId") Long ruleId,
                       @Param("ruleRevision") Long ruleRevision,
                       @Param("dueDate") LocalDate dueDate,
                       @Param("userId") long userId);

    List<Reminder> reminders(@Param("userId") long userId, @Param("spaceId") long spaceId);

    List<Rule> rules(@Param("spaceId") long spaceId);

    List<Review> records(@Param("nodeId") long nodeId);
}
