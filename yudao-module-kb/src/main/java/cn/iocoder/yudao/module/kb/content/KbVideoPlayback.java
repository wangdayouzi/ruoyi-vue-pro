package cn.iocoder.yudao.module.kb.content;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;

@Service
@RequiredArgsConstructor
public class KbVideoPlayback {
    private static final String PREFIX = "kb:video:ticket:";
    private static final Duration LIFETIME = Duration.ofHours(2);

    private final KbDocumentService documents;
    private final KbIdentityService identity;
    private final StringRedisTemplate redis;

    public record Source(KbDocumentStore.Attachment attachment, boolean preview) {
    }

    public String issue(Principal actor, long id, long version, boolean preview) {
        video(actor, id, version, preview);
        String ticket = UUID.randomUUID().toString();
        redis.opsForValue().set(PREFIX + ticket, actor.userId() + ":" + id + ":" + version + ":" + preview, LIFETIME);
        return ticket;
    }

    public Source resolve(String ticket) {
        if (ticket == null || !ticket.matches("[0-9a-f-]{36}")) throw exception(NOT_FOUND);
        String value = redis.opsForValue().get(PREFIX + ticket);
        if (value == null) throw exception(NOT_FOUND);
        String[] fields = value.split(":", -1);
        if (fields.length != 4) throw exception(NOT_FOUND);
        try {
            boolean preview = Boolean.parseBoolean(fields[3]);
            return new Source(video(identity.resolve(Long.parseLong(fields[0])),
                    Long.parseLong(fields[1]), Long.parseLong(fields[2]), preview), preview);
        } catch (ServiceException | IllegalArgumentException denied) {
            throw exception(NOT_FOUND);
        }
    }

    private KbDocumentStore.Attachment video(Principal actor, long id, long version, boolean preview) {
        var attachment = documents.readAttachment(actor, id, version, preview);
        if (!KbPrivateFiles.isVideoMime(attachment.contentType())) throw exception(NOT_FOUND);
        return attachment;
    }
}
