package cn.iocoder.yudao.module.kb.attribute;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbLabelMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class KbLabelService {
    private final KbLabelMapper labels;
    private final KbSpaceService spaces;
    private final KbStore store;

    public List<KbLabelMapper.Label> list(Principal actor, long spaceId) {
        requireManager(actor, spaceId);
        return labels.list(spaceId);
    }

    @Transactional(rollbackFor = Exception.class)
    public void save(Principal actor, long spaceId, Long id, String name, String color) {
        lockAndRequireManager(actor, spaceId);
        try {
            if (id == null) {
                labels.insert(spaceId, name.trim(), color);
            } else {
                if (!labels.update(spaceId, id, name.trim(), color)) throw exception(NOT_FOUND);
                labels.queueDocuments(spaceId, id);
            }
        } catch (DuplicateKeyException duplicate) {
            throw invalidParamException("该知识库已有同名标签");
        }
        store.audit(actor.userId(), null, spaceId, id == null ? "LABEL_CREATED" : "LABEL_RENAMED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(Principal actor, long spaceId, long id) {
        lockAndRequireManager(actor, spaceId);
        if (!labels.exists(spaceId, id)) throw exception(NOT_FOUND);
        labels.queueDocuments(spaceId, id);
        labels.delete(spaceId, id);
        store.audit(actor.userId(), null, spaceId, "LABEL_DELETED");
    }

    private void requireManager(Principal actor, long spaceId) {
        if (!spaces.get(actor, spaceId).canManage()) throw exception(FORBIDDEN);
    }

    private void lockAndRequireManager(Principal actor, long spaceId) {
        if (store.space(spaceId, true) == null) throw exception(NOT_FOUND);
        requireManager(actor, spaceId);
    }
}
