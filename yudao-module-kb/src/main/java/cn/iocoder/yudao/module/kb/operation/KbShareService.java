package cn.iocoder.yudao.module.kb.operation;

import cn.iocoder.yudao.module.kb.dal.postgresql.KbShareMapper;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.Attachment;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.UNAUTHORIZED;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class KbShareService {

    private static final ErrorCode INVALID = new ErrorCode(404, "分享链接无效或已过期");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final BCryptPasswordEncoder PASSWORDS = new BCryptPasswordEncoder(10);

    public enum Scope { PUBLIC, MEMBER }
    public record Create(@NotNull Scope scope, Instant expiresAt,
                         @Size(max = 32) String accessCode,
                         @NotNull @Size(max = 100) List<@NotNull @Positive Long> recipients,
                         boolean permanent) {
        public Create(Scope scope, Instant expiresAt, String accessCode, List<Long> recipients) {
            this(scope, expiresAt, accessCode, recipients, false);
        }
    }
    public record Created(long id, String token) {
    }
    public record ShareView(long id, Scope scope, Instant expiresAt, Instant revokedAt, boolean codeRequired) {
    }
    public record SharedDocument(long versionNo, String title, String body, String filename, String contentType,
                                 boolean watermarkEnabled) {
    }
    public record Share(long id, long nodeId, Scope scope, String accessCodeHash, Instant expiresAt, Instant revokedAt) {
    }
    public record ReadAccess(long shareId, long nodeId, long version, Long userId, Attachment attachment) {
    }

    private final KbShareMapper mapper;
    private final KbStore store;
    private final KbNodeStore nodeStore;
    private final KbNodeService nodes;
    private final KbDocumentStore documents;
    private final KbIdentityService identity;

    @Transactional(rollbackFor = Exception.class)
    public Created create(Principal actor, long id, Create input) {
        var node = nodes.requireLocked(actor, id, Action.SHARE);
        if (node.draft() || documents.document(id) == null) throw exception(INVALID);
        Instant now = Instant.now();
        if (input.permanent() && input.expiresAt() != null) {
            throw invalidParamException("永久有效的分享不能设置到期时间");
        }
        if (!input.permanent() && (input.expiresAt() == null || !input.expiresAt().isAfter(now)
                || input.expiresAt().isAfter(now.plus(Duration.ofDays(365))))) {
            throw invalidParamException("分享有效期须在未来 365 天内");
        }
        List<Long> recipients = input.recipients().stream().distinct().toList();
        if (input.scope() == Scope.PUBLIC && !recipients.isEmpty() || input.scope() == Scope.MEMBER && recipients.isEmpty()) {
            throw invalidParamException("成员分享须指定接收人，公开链接无需接收人");
        }
        for (long recipient : recipients) {
            try {
                nodes.require(identity.resolve(recipient), id, Action.VIEW);
            } catch (ServiceException denied) {
                throw invalidParamException("接收人必须具备文档查看权限");
            }
        }
        String code = input.accessCode();
        String hash = null;
        if (code != null && !code.isBlank()) {
            if (code.getBytes(StandardCharsets.UTF_8).length > 72 || code.length() < 4) {
                throw invalidParamException("访问码长度无效");
            }
            hash = PASSWORDS.encode(code);
        }
        byte[] entropy = new byte[32];
        RANDOM.nextBytes(entropy);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        long shareId = mapper.create(id, digest(token), input.scope().name(),
                hash, input.expiresAt(), actor.userId());
        if (!recipients.isEmpty()) mapper.addRecipients(shareId, recipients);
        audit(actor, node.spaceId(), id, "SHARE_CREATED");
        return new Created(shareId, token);
    }

    public List<ShareView> list(Principal actor, long id) {
        nodes.require(actor, id, Action.SHARE);
        return mapper.list(id).stream()
                .map(share -> new ShareView(share.id(), share.scope(), share.expiresAt(), share.revokedAt(),
                        share.accessCodeHash() != null)).toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public void revoke(Principal actor, long id, long shareId) {
        var node = nodes.requireLocked(actor, id, Action.SHARE);
        int changed = mapper.revoke(actor.userId(), shareId, id);
        if (changed == 0) throw exception(INVALID);
        audit(actor, node.spaceId(), id, "SHARE_REVOKED");
    }

    public record AccessStatus(boolean loginRequired, boolean codeRequired) {
    }

    public AccessStatus accessStatus(String token, Long userId) {
        Share share = findByToken(token);
        try {
            requireActive(share, userId, Action.VIEW);
        } catch (ServiceException denied) {
            if (denied.getCode() == UNAUTHORIZED.getCode()) return new AccessStatus(true, false);
            throw denied;
        }
        return new AccessStatus(false, share.accessCodeHash() != null);
    }

    public SharedDocument read(String token, String code, Long userId) {
        Share share = authenticate(token, code, userId, Action.VIEW);
        var document = documents.document(share.nodeId());
        var data = documents.version(share.nodeId(), document.versionNo());
        var attachment = data.attachmentId() == null ? null : documents.attachment(data.attachmentId(), false);
        return new SharedDocument(document.versionNo(), data.title(), data.body(),
                attachment == null ? null : attachment.filename(), attachment == null ? null : attachment.contentType(),
                store.watermarkEnabled(share.nodeId()));
    }

    public ReadAccess preview(String token, String code, Long userId) {
        Share share = authenticate(token, code, userId, Action.PREVIEW);
        var document = documents.document(share.nodeId());
        Attachment attachment = attachment(share.nodeId(), document.versionNo(), null);
        return new ReadAccess(share.id(), share.nodeId(), document.versionNo(),
                share.scope() == Scope.PUBLIC ? null : userId, attachment);
    }

    public Attachment image(String token, String code, Long userId, UUID imageId) {
        Share share = authenticate(token, code, userId, Action.VIEW);
        var document = documents.document(share.nodeId());
        return attachment(share.nodeId(), document.versionNo(), imageId);
    }

    public Attachment fromTicket(long shareId, long version, Long userId) {
        Share share = mapper.fromTicket(shareId);
        requireActive(share, userId, Action.PREVIEW);
        // A share shows the current published version, even when a previously issued ticket names an older version.
        if (documents.document(share.nodeId()).versionNo() != version) throw exception(INVALID);
        return attachment(share.nodeId(), version, null);
    }

    private Attachment attachment(long nodeId, long version, UUID imageId) {
        UUID id = imageId == null ? documents.version(nodeId, version).attachmentId() : imageId;
        if (id == null || imageId != null && !documents.hasImage(nodeId, version, imageId)) throw exception(INVALID);
        var row = documents.attachment(id, false);
        if (row == null || !Objects.equals(row.boundNodeId(), nodeId)) throw exception(INVALID);
        return row;
    }

    private Share authenticate(String token, String code, Long userId, Action action) {
        Share share = findByToken(token);
        requireActive(share, userId, action);
        if (share.accessCodeHash() != null) {
            if (code == null || code.getBytes(StandardCharsets.UTF_8).length > 72) throw exception(INVALID);
            int attempts = mapper.recordAttempt(share.id());
            if (attempts > 30 || !PASSWORDS.matches(code, share.accessCodeHash())) throw exception(INVALID);
            mapper.clearAttempts(share.id());
        }
        return share;
    }

    private Share findByToken(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) throw exception(INVALID);
        return mapper.findByToken(digest(token));
    }

    private void requireActive(Share share, Long userId, Action action) {
        if (share == null || share.revokedAt() != null
                || (share.expiresAt() != null && !share.expiresAt().isAfter(Instant.now()))) {
            throw exception(INVALID);
        }
        var node = nodeStore.find(share.nodeId());
        var document = documents.document(share.nodeId());
        if (node == null || store.space(node.spaceId(), false) == null || node.recycledAt() != null || node.draft() || document == null
                || document.publishedAt() == null) throw exception(INVALID);
        if (share.scope() == Scope.MEMBER) {
            if (userId == null) throw exception(UNAUTHORIZED);
            if (!Boolean.TRUE.equals(mapper.isRecipient(share.id(), userId))) throw exception(INVALID);
            try {
                nodes.require(identity.resolve(userId), share.nodeId(), action);
            } catch (ServiceException denied) {
                throw exception(INVALID);
            }
        }
    }

    private static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void audit(Principal actor, long spaceId, long nodeId, String action) {
        Long org = actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null;
        store.auditNode(actor.userId(), org, spaceId, nodeId, action);
    }
}
