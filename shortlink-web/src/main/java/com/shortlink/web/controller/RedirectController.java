package com.shortlink.web.controller;

import com.shortlink.common.exception.BizException;
import com.shortlink.common.model.ErrorCode;
import com.shortlink.common.util.ShortCodeValidator;
import com.shortlink.service.RedirectService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

/**
 * 短链重定向接口（读链路入口）。
 * <p>命中返回 302 + Location；不存在返回 404 JSON（而非跳转错误页，契约统一）。</p>
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class RedirectController {

    private final RedirectService redirectService;

    @GetMapping("/{shortCode}")
    public ResponseEntity<Void> redirect(@PathVariable String shortCode, HttpServletRequest request) {
        // 格式白名单：非法格式直接 404，不进入查询链路
        if (!ShortCodeValidator.isValid(shortCode)) {
            throw new BizException(ErrorCode.SHORT_CODE_NOT_FOUND);
        }
        String originUrl = redirectService.resolve(shortCode);
        if (originUrl == null) {
            throw new BizException(ErrorCode.SHORT_CODE_NOT_FOUND);
        }
        // 点击事件异步入 Stream（主线程立即返回，不受日志链路背压影响）
        redirectService.recordClick(shortCode, clientIp(request), request.getHeader("User-Agent"));
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(originUrl)).build();
    }

    private String clientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
