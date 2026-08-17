package com.shortlink.common.util;

/**
 * 短码格式校验：仅允许 Base62 字符集，长度 1~12。
 * 自定义短码额外要求最小长度（防止单/双字符短码被恶意抢注）。
 */
public final class ShortCodeValidator {

    private static final int MAX_LENGTH = 12;

    /** 自定义短码最小长度（系统生成的 Base62 雪花码不受此限制） */
    private static final int MIN_CUSTOM_LENGTH = 4;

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

    /** 自定义短码校验：Base62 字符集 + 长度 {@value #MIN_CUSTOM_LENGTH}~12 */
    public static boolean isValidCustomCode(String shortCode) {
        return isValid(shortCode) && shortCode.length() >= MIN_CUSTOM_LENGTH;
    }

    private static boolean isBase62Char(char c) {
        return (c >= '0' && c <= '9')
                || (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z');
    }
}
