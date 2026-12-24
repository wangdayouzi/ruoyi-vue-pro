package cn.iocoder.yudao.server.controller.admin;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.document.OnlyOfficeConverter;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import jakarta.annotation.security.PermitAll;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Base64;
import java.util.UUID;

/** 仅在启用 OnlyOffice 转换时提供。随机票据只对应本次转换的文件，结束立即删除。 */
@RestController
@ConditionalOnProperty(name = "yudao.document.converter", havingValue = "onlyoffice")
public class OfficeSourceController implements OnlyOfficeConverter.Sources {
    private static final String PREFIX = "document:conversion:";
    private final StringRedisTemplate redis;
    private final String sourceUrl;

    public OfficeSourceController(StringRedisTemplate redis, @Value("${onlyoffice.callback-url}") String callback) {
        this.redis = redis;
        int index = callback.indexOf("/admin-api/");
        if (index < 1) {
            throw new IllegalArgumentException("onlyoffice.callback-url 缺少 /admin-api/ 路径");
        }
        sourceUrl = callback.substring(0, index) + "/admin-api/document/conversion-source?ticket=";
    }

    @Override
    public String publish(String ticket, byte[] bytes) {
        redis.opsForValue().set(PREFIX + ticket, Base64.getEncoder().encodeToString(bytes), Duration.ofMinutes(3));
        return sourceUrl + ticket;
    }

    @Override
    public void remove(String ticket) {
        redis.delete(PREFIX + ticket);
    }

    @PermitAll
    @TenantIgnore
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    @GetMapping("/document/conversion-source")
    public ResponseEntity<byte[]> download(@RequestParam("ticket") UUID ticket) {
        String data = redis.opsForValue().get(PREFIX + ticket);
        if (data == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(Base64.getDecoder().decode(data));
    }
}
