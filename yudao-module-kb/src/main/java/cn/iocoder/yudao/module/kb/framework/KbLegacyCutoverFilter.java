package cn.iocoder.yudao.module.kb.framework;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 50)
@ConditionalOnProperty(prefix = "yudao.kb", name = "retire-legacy", havingValue = "true")
public class KbLegacyCutoverFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (path.equals("/admin-api/pms/kb") || path.startsWith("/admin-api/pms/kb/")) {
            response.setStatus(HttpServletResponse.SC_GONE);
            response.setContentType("application/json;charset=UTF-8");
            response.setHeader("Cache-Control", "no-store");
            response.getWriter().write("""
                    {"code":410,"msg":"旧知识库已下线，请访问新版知识库","data":null}
                    """);
            return;
        }
        chain.doFilter(request, response);
    }
}
