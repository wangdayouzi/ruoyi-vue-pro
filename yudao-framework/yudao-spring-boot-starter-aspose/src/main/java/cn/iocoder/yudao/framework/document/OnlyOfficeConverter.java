package cn.iocoder.yudao.framework.document;

import cn.hutool.jwt.JWTUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.UUID;

/** 同步转换。每次使用独立的下载凭据和缓存键，不复用跨租户结果。 */
public final class OnlyOfficeConverter implements OfficeConverter {
    public interface Sources {
        String publish(String ticket, byte[] bytes);
        void remove(String ticket);
    }

    private final Sources sources;
    private final URI endpoint;
    private final byte[] secret;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public OnlyOfficeConverter(Sources sources, String server, String secret) {
        this.sources = sources;
        this.endpoint = URI.create(server.replaceAll("/+$", "") + "/converter");
        if (endpoint.getHost() == null || !endpoint.getScheme().matches("https?") || secret.isBlank()
                || secret.equals("yudao-onlyoffice-secret") || secret.equals("yudao-onlyoffice-jwt-2026")) {
            throw new IllegalArgumentException("请配置有效的 OnlyOffice 服务地址及独立的 JWT 密钥");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public byte[] toPdf(byte[] source, String extension) throws IOException {
        String format = OfficeConverter.format(extension);
        String ticket = UUID.randomUUID().toString();
        var params = new LinkedHashMap<String, Object>();
        params.put("async", false);
        params.put("filetype", format);
        params.put("outputtype", "pdf");
        params.put("key", UUID.randomUUID().toString());
        params.put("url", sources.publish(ticket, source));
        try {
            params.put("exp", Instant.now().plusSeconds(180).getEpochSecond());
            params.put("token", JWTUtil.createToken(params, secret));
            var request = HttpRequest.newBuilder(endpoint).header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(params)));
            var result = json.readTree(send(request, 1024 * 1024));
            if (result.has("error") || !result.path("endConvert").asBoolean()) {
                throw new IOException("OnlyOffice 转换未完成，错误码 " + result.path("error").asInt(-1));
            }
            URI file = URI.create(result.path("fileUrl").asText());
            if (!endpoint.getScheme().equalsIgnoreCase(file.getScheme())
                    || !endpoint.getRawAuthority().equalsIgnoreCase(file.getRawAuthority())) {
                throw new IOException("OnlyOffice 返回的下载地址与转换服务不同源");
            }
            byte[] pdf = send(HttpRequest.newBuilder(file).GET(), 64 * 1024 * 1024);
            if (pdf.length < 5 || !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
                throw new IOException("OnlyOffice 返回的文件不是 PDF");
            }
            if (OfficeConverter.pageCount(pdf) < 1) {
                throw new IOException("OnlyOffice 返回空 PDF");
            }
            return pdf;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("OnlyOffice 请求被中断", ex);
        } finally {
            sources.remove(ticket);
        }
    }

    private byte[] send(HttpRequest.Builder request, int limit) throws IOException, InterruptedException {
        var response = http.send(request.timeout(Duration.ofSeconds(120)).build(),
                HttpResponse.BodyHandlers.ofInputStream());
        try (var body = response.body()) {
            if (response.statusCode() != 200) {
                throw new IOException("OnlyOffice HTTP " + response.statusCode());
            }
            byte[] bytes = body.readNBytes(limit + 1);
            if (bytes.length > limit) {
                throw new IOException("OnlyOffice 响应过大");
            }
            return bytes;
        }
    }
}
