package cn.iocoder.yudao.module.pms.framework.web;

import lombok.RequiredArgsConstructor;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDateTime;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.KNOWLEDGE_DOCUMENT_SHARE_INVALID;

/** 作者版仅校验分享令牌。保留历史 PMS 链接的限制，避免恢复作者版后将受保护的文档公开。 */
@Aspect
@Component
@RequiredArgsConstructor
public class PmsShareLinkGuard {

    private final JdbcTemplate jdbc;

    // 仅在 PMS 已确认分享和文档有效后检查。原版表没有两个扩展列，按列名读取可兼容两种表结构。
    @AfterReturning(pointcut = "execution(* cn.iocoder.yudao.module.pms.service.kb.interaction."
            + "PmsKnowledgeDocumentShareService.getDocumentByShareToken(..)) && args(token)", argNames = "token")
    public void checkShare(String token) {
        var rows = jdbc.queryForList("SELECT * FROM pms_knowledge_document_share WHERE token = ?", token);
        if (rows.size() != 1 || rows.get(0).get("access_code_hash") != null) {
            // 作者版没有访问码输入和验证流程，不能仅凭令牌访问此类历史分享。
            throw exception(KNOWLEDGE_DOCUMENT_SHARE_INVALID);
        }
        Object expiry = rows.get(0).get("expire_time");
        if (expiry == null) {
            return;
        }
        if (expiry instanceof Timestamp timestamp) {
            expiry = timestamp.toLocalDateTime();
        }
        if (!(expiry instanceof LocalDateTime time) || !time.isAfter(LocalDateTime.now())) {
            throw exception(KNOWLEDGE_DOCUMENT_SHARE_INVALID);
        }
    }
}
