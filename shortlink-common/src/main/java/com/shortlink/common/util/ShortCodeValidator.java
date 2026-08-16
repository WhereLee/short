package com.shortlink.common.util;

/**
 * 短码格式校验：仅允许 Base62 字符集，长度 1~12。
 */
public final class ShortCodeValidator {

    private static final int MAX_LENGTH = 12;

    private ShortCodeValidator() {
    }

    public static boolean isValid(String shortCode) {
        if (shortCode == null || shortCode.isEmpty() || shortCode.length() > MAX_LENGTH) {
            return false;
        }
        for (char c : shortCode.toCharArray()) {
            if (!isBase62Char(c)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isBase62Char(char c) {
        return (c >= '0' && c <= '9')
                || (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z');
    }
}
