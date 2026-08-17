package com.shortlink.common.util;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;

/**
 * URL 校验工具。
 */
public final class UrlUtils {

    private UrlUtils() {
    }

    /**
     * 校验是否为合法 http/https URL。
     * <ul>
     *   <li>协议白名单：http / https（拒绝 javascript:、file: 等危险协议）</li>
     *   <li>必须带 host</li>
     *   <li>长度上限由调用方校验（本方法只做格式校验）</li>
     * </ul>
     */
    public static boolean isValidHttpUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        String trimmed = url.trim();
        if (trimmed.length() > 2048) {
            return false;
        }
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null) {
                return false;
            }
            String lowerScheme = scheme.toLowerCase();
            if (!lowerScheme.equals("http") && !lowerScheme.equals("https")) {
                return false;
            }
            return uri.getHost() != null && !uri.getHost().isBlank();
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /**
     * 提取 URL 的 host（小写），用于域名黑名单等安全校验。
     *
     * @return host；解析失败或无 host 时返回 {@code null}
     */
    public static String extractHost(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            String host = new URI(url.trim()).getHost();
            return host == null || host.isBlank() ? null : host.toLowerCase();
        } catch (URISyntaxException e) {
            return null;
        }
    }

    /**
     * SSRF 防护：校验 URL 的目标地址是否为内网地址。
     * <p>攻击者可能创建指向内网服务（如云元数据 {@code 169.254.169.254}）的短链，
     * 诱导用户访问后泄露内网信息。本方法在创建时拒绝内网目标。</p>
     *
     * @return true=安全（公网或无法解析）；false=内网地址，应拒绝
     */
    public static boolean isSafePublicUrl(String url) {
        String host = extractHost(url);
        if (host == null) {
            return false;
        }
        // 直接拒绝明显的内网主机名
        if (host.equals("localhost") || host.equals("localhost.localdomain")
                || host.endsWith(".local") || host.endsWith(".internal")) {
            return false;
        }
        // DNS 解析后检查 IP
        try {
            InetAddress addr = InetAddress.getByName(host);
            return !isPrivateAddress(addr);
        } catch (UnknownHostException e) {
            // 无法解析的域名放行（交给用户浏览器处理）
            return true;
        }
    }

    /** 判断 IP 是否为私有地址（RFC 1918 + 链路本地 + 环回 + 云元数据） */
    private static boolean isPrivateAddress(InetAddress addr) {
        // 云元数据服务（AWS/GCP/Azure 通用）
        byte[] bytes = addr.getAddress();
        if (bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            int b2 = bytes[2] & 0xFF;
            // 169.254.169.254（云元数据）
            if (b0 == 169 && b1 == 254 && b2 == 169 && (bytes[3] & 0xFF) == 254) {
                return true;
            }
        }
        return addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isAnyLocalAddress();
    }
}
