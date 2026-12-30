package cn.iocoder.yudao.server;

import cn.iocoder.yudao.framework.web.config.WebProperties;
import cn.iocoder.yudao.framework.web.config.YudaoWebAutoConfiguration;
import cn.iocoder.yudao.module.kb.controller.admin.space.KbSpaceController;
import cn.iocoder.yudao.module.pms.controller.admin.kb.library.PmsKnowledgeLibraryController;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.HandlerInterceptor;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.handler;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class KnowledgeBaseRoutesTest {
    @TestConfiguration
    @ComponentScan(basePackages = {"cn.iocoder.yudao.module.kb", "cn.iocoder.yudao.module.pms"},
            useDefaultFilters = false, includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = Filter.class))
    static class KnowledgeFilters {}

    @Test
    void bothMenusReachTheirOwnControllerWithTheModuleFilters() {
        new WebApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(KnowledgeFilters.class).run(context -> {
            // 只验证请求能通过模块过滤器并命中真实路由。匹配后停止，不调用业务服务。
            var mvc = MockMvcBuilders.standaloneSetup(new PmsKnowledgeLibraryController(),
                            new KbSpaceController(null, null, null, null, null, null))
                    .setCustomHandlerMapping(new YudaoWebAutoConfiguration()
                            .webMvcRegistrations(new WebProperties())::getRequestMappingHandlerMapping)
                    .addFilters(context.getBeansOfType(Filter.class).values().toArray(Filter[]::new))
                    .addInterceptors(new HandlerInterceptor() {
                        @Override
                        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                            return false;
                        }
                    }).build();
            mvc.perform(get("/admin-api/pms/kb/library/page"))
                    .andExpect(handler().handlerType(PmsKnowledgeLibraryController.class))
                    .andExpect(handler().methodName("getLibraryPage"));
            mvc.perform(get("/admin-api/kb/space/list"))
                    .andExpect(handler().handlerType(KbSpaceController.class))
                    .andExpect(handler().methodName("list"));
        });
    }
}
