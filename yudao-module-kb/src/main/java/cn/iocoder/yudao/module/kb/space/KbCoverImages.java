package cn.iocoder.yudao.module.kb.space;

import cn.iocoder.yudao.module.infra.api.file.FileApi;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.function.Predicate;
import java.util.function.UnaryOperator;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

/** 知识库封面只保存已登记的文件地址，读取时根据存储配置生成访问地址。 */
@Component
public record KbCoverImages(Predicate<String> registered, UnaryOperator<String> signer) {

    @Autowired
    public KbCoverImages(FileApi files) {
        this(files::isFileRegistered, files::presignGetUrlQuietly);
    }

    String displayUrl(String url) {
        return url == null ? null : signer.apply(url);
    }

    // 未传字段时兼容旧客户端，显式空串表示恢复原封面。签名参数只用于访问，不入库。
    String resolve(String value, String previous) {
        if (value == null) return previous;
        if (value.isBlank()) return null;
        int query = value.indexOf('?');
        String url = query < 0 ? value : value.substring(0, query);
        if (url.equals(previous)) return previous;
        if (!url.matches("(?i)^(?:https?://[^/ ?#]+)?/(?:[^/?# ]+/)*kb-covers/(?:[^/?# ]+/)*[a-z0-9_-]+[.](jpg|jpeg|png|webp)$")
                || !registered.test(url)) {
            throw invalidParamException("请重新上传有效的知识库封面图片");
        }
        return url;
    }
}
