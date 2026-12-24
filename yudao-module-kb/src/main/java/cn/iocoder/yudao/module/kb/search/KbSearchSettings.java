package cn.iocoder.yudao.module.kb.search;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 新版知识库搜索配置。 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "yudao.kb")
public class KbSearchSettings {

    private boolean fullTextEnabled = true;

}
