package com.shortlink.web.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 安全响应头过滤器：为所有响应添加安全相关的 HTTP 头。
 *
 * <ul>
 *   <li>{@code X-Content-Type-Options: nosniff} — 防止 MIME 类型嗅探</li>
 *   <li>{@code X-Frame-Options: DENY} — 防止点击劫持</li>
 *   <li>{@code X-XSS-Protection: 0} — 现代浏览器已弃用，设为 0 避免副作用</li>
 *   <li>{@code Referrer-Policy: strict-origin-when-cross-origin} — 限制 Referer 泄露</li>
 *   <li>{@code Cache-Control: no-store}（仅 API 响应）— 防止敏感数据缓存</li>
 * </ul>
 */
@Component
@Order(-200)  // 在 RequestLoggingFilter 之前执行
public class SecurityHeadersFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("X-XSS-Protection", "0");
        response.setHeader("Referrer-Policy", "strict-origin-when-cross-origin");
        if (request.getRequestURI().startsWith("/api/")) {
            response.setHeader("Cache-Control", "no-store");
        }
        filterChain.doFilter(request, response);
    }
}
