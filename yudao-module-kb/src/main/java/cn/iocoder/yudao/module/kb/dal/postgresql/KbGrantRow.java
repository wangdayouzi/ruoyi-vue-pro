package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Grant;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.SubjectType;

import java.time.Instant;

public record KbGrantRow(long resourceId, SubjectType subjectType, long subjectId, boolean includeDescendants,
                         long actions, Instant expiresAt) {

    public Grant grant() {
        return new Grant(subjectType, subjectId, includeDescendants, actions, expiresAt);
    }
}
