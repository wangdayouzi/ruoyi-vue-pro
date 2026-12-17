package cn.iocoder.yudao.module.kb.operation;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbAuditMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbAuditMapper.AuditItem;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;

@Service
@RequiredArgsConstructor
public class KbAuditService {
    private final KbSpaceService spaces;
    private final KbAuditMapper audits;

    public List<AuditItem> list(Principal actor, long spaceId, Long beforeId) {
        if (!spaces.get(actor, spaceId).canManage()) throw exception(FORBIDDEN);
        return audits.list(spaceId, beforeId == null ? Long.MAX_VALUE : beforeId);
    }
}
