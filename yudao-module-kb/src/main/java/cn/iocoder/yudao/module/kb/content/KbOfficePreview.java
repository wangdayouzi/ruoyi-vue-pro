package cn.iocoder.yudao.module.kb.content;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
public class KbOfficePreview {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Set<String> WORD = Set.of("doc", "docx");
    private static final Set<String> CELL = Set.of("xls", "xlsx");
    private static final Set<String> SLIDE = Set.of("ppt", "pptx");
    private static final Set<String> EXAMPLE_SECRETS = Set.of("yudao-onlyoffice-secret", "yudao-onlyoffice-jwt-2026");
    private final KbDocumentService documents;
    private final KbIdentityService identity;
    private final ObjectMapper json;
    private final String documentServer;
    private final String source;
    private final String secret;

    public KbOfficePreview(KbDocumentService documents, KbIdentityService identity, ObjectMapper json,
                           @Value("${onlyoffice.doc-server-url:}") String documentServer,
                           @Value("${onlyoffice.callback-url:}") String callbackUrl,
                           @Value("${onlyoffice.jwt-secret:}") String secret) {
        this.documents = documents;
        this.identity = identity;
        this.json = json;
        this.documentServer = documentServer;
        this.secret = secret;
        int endpoint = callbackUrl.indexOf("/admin-api/");
        this.source = endpoint < 0 ? "" : callbackUrl.substring(0, endpoint) + "/admin-api/kb/document/office-source";
    }

    public Map<String, Object> configuration(Principal actor, long nodeId, long version) {
        var attachment = documents.readAttachment(actor, nodeId, version, true);
        return configuration(attachment, source, issueTicket("actor", actor.userId(), nodeId, version));
    }

    public Map<String, Object> shareConfiguration(long shareId, long version, Long userId,
                                                   KbDocumentStore.Attachment attachment) {
        return configuration(attachment, shareSource(), issueTicket("share", userId == null ? 0 : userId, shareId, version));
    }

    public Map<String, Object> recycleConfiguration(long actor, long nodeId, long revision,
                                                     KbDocumentStore.Attachment attachment) {
        return configuration(attachment, recycleSource(), issueTicket("recycle", actor, nodeId, revision));
    }

    public Ticket recycleTicket(String ticket, String authorization) {
        return authorizeSource(recycleSource(), ticket, "recycle", authorization);
    }

    private String issueTicket(String kind, long actor, long resource, long version) {
        if (!hasPrivateSecret()) throw invalidParamException("Office 预览需要配置独立的 JWT 密钥");
        String body = kind + ":" + actor + ":" + resource + ":" + version + ":" + Instant.now().plusSeconds(180).getEpochSecond();
        return text(body) + "." + sign("kb-office-source:" + body);
    }

    private Map<String, Object> configuration(KbDocumentStore.Attachment attachment, String endpoint, String ticket) {
        if (documentServer.isBlank() || source.isBlank() || secret.isBlank()) {
            throw invalidParamException("Office 预览尚未配置");
        }
        String name = attachment.filename();
        String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
        String type = WORD.contains(ext) ? "word" : CELL.contains(ext) ? "cell" : SLIDE.contains(ext) ? "slide"
                : "pdf".equals(ext) && MediaType.APPLICATION_PDF_VALUE.equals(attachment.contentType()) ? "pdf" : null;
        if (type == null) {
            throw invalidParamException("该文件无需通过 Office 预览");
        }
        String key = UUID.randomUUID().toString();
        String url = sourceUrl(endpoint, ticket);
        var config = new LinkedHashMap<String, Object>();
        config.put("document", Map.of("fileType", ext, "key", key, "title", name, "url", url,
                "permissions", Map.of("edit", false, "download", false, "print", false, "comment", false,
                        "copy", true, "review", false)));
        config.put("documentType", type);
        var customization = new LinkedHashMap<String, Object>(Map.of("plugins", false, "chat", false,
                "ai", Map.of("disabled", true), "anonymous", Map.of("request", false)));
        if ("pdf".equals(type)) {
            customization.put("compactToolbar", true);
        }
        config.put("editorConfig", Map.of("mode", "view", "lang", "zh-CN", "customization", customization));
        config.put("height", "100%");
        config.put("width", "100%");
        try {
            String payload = text("{\"alg\":\"HS256\",\"typ\":\"JWT\"}") + "."
                    + ENCODER.encodeToString(json.writeValueAsBytes(config));
            config.put("token", payload + "." + sign(payload));
            return Map.of("docServerUrl", documentServer, "config", config);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("无法生成 Office 预览配置", failure);
        }
    }

    public KbDocumentStore.Attachment resolve(String ticket, String authorization) {
        Ticket payload = authorizeSource(source, ticket, "actor", authorization);
        try {
            return documents.readAttachment(identity.resolve(payload.actor()), payload.resource(), payload.version(), true);
        } catch (cn.iocoder.yudao.framework.common.exception.ServiceException denied) {
            throw exception(NOT_FOUND);
        }
    }

    public Ticket shareTicket(String ticket, String authorization) {
        return authorizeSource(shareSource(), ticket, "share", authorization);
    }

    private String shareSource() {
        return source.replace("/kb/document/office-source", "/kb/share/office-source");
    }

    private String recycleSource() {
        return source.replace("/kb/document/office-source", "/kb/document/recycle-office-source");
    }

    private String sourceUrl(String endpoint, String ticket) {
        return UriComponentsBuilder.fromUriString(endpoint).queryParam("ticket", ticket).build().toUriString();
    }

    private boolean hasPrivateSecret() {
        return !secret.isBlank() && !EXAMPLE_SECRETS.contains(secret);
    }

    private Ticket authorizeSource(String endpoint, String ticket, String kind, String authorization) {
        var access = decode(ticket, kind);
        if (endpoint.isBlank() || authorization == null || !authorization.startsWith("Bearer ")
                || authorization.length() > 8192) {
            throw exception(NOT_FOUND);
        }
        try {
            var parts = authorization.substring("Bearer ".length()).split("\\.", -1);
            if (parts.length != 3 || !MessageDigest.isEqual(
                    sign(parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII),
                    parts[2].getBytes(StandardCharsets.US_ASCII))) {
                throw exception(NOT_FOUND);
            }
            var decoder = Base64.getUrlDecoder();
            var header = json.readTree(decoder.decode(parts[0]));
            var claims = json.readTree(decoder.decode(parts[1]));
            if (!"HS256".equals(header.path("alg").asText())
                    || !sourceUrl(endpoint, ticket).equals(claims.path("payload").path("url").asText())
                    || (claims.has("operation") && !"download".equals(claims.path("operation").asText()))
                    || (claims.has("exp") && claims.path("exp").asLong() <= Instant.now().getEpochSecond())) {
                throw exception(NOT_FOUND);
            }
            return access;
        } catch (IOException | IllegalArgumentException invalid) {
            throw exception(NOT_FOUND);
        }
    }

    public record Ticket(long actor, long resource, long version) {
    }

    private Ticket decode(String ticket, String requiredKind) {
        if (!hasPrivateSecret() || ticket == null || ticket.length() > 256) {
            throw exception(NOT_FOUND);
        }
        try {
            String[] parts = ticket.split("\\.", -1);
            if (parts.length != 2) throw exception(NOT_FOUND);
            String body = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(sign("kb-office-source:" + body).getBytes(StandardCharsets.UTF_8),
                    parts[1].getBytes(StandardCharsets.UTF_8))) {
                throw exception(NOT_FOUND);
            }
            String[] values = body.split(":", -1);
            if (values.length != 5 || !requiredKind.equals(values[0])
                    || Long.parseLong(values[4]) <= Instant.now().getEpochSecond()) {
                throw exception(NOT_FOUND);
            }
            return new Ticket(Long.parseLong(values[1]), Long.parseLong(values[2]), Long.parseLong(values[3]));
        } catch (IllegalArgumentException invalid) {
            throw exception(NOT_FOUND);
        }
    }

    private static String text(String value) {
        return ENCODER.encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private String sign(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return ENCODER.encodeToString(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("无法签署 Office 预览凭证", failure);
        }
    }
}
