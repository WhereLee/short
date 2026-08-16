package com.shortlink.common.util;

/**
 * Base62 编解码：将雪花 ID 压缩为短码。
 * 字符集为 URL 安全字符（数字 + 大小写字母），62 进制下 19 位十进制数压缩为约 11 位。
 */
public final class Base62 {

    private static final char[] ALPHABET =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final int BASE = ALPHABET.length;

    private Base62() {
    }

    public static String encode(long value) {
        // 按无符号 64 位解释：雪花 ID 最高位为符号位，Java long 可能为负，
        // 但 ID 语义上无符号，编码/解码必须保持 bit pattern 往返一致
        if (value == 0) {
            return String.valueOf(ALPHABET[0]);
        }
        StringBuilder sb = new StringBuilder(12);
        long v = value;
        while (v != 0) {
            int digit = (int) Long.remainderUnsigned(v, BASE);
            sb.append(ALPHABET[digit]);
            v = Long.divideUnsigned(v, BASE);
        }
        return sb.reverse().toString();
    }

    public static long decode(String base62) {
        if (base62 == null || base62.isEmpty()) {
            throw new IllegalArgumentException("base62 must not be blank");
        }
        long result = 0L;
        for (char c : base62.toCharArray()) {
            int digit = indexOf(c);
            if (digit < 0) {
                throw new IllegalArgumentException("illegal base62 character: " + c);
            }
            result = result * BASE + digit;
        }
        return result;
    }

    private static int indexOf(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'A' && c <= 'Z') {
            return c - 'A' + 10;
        }
        if (c >= 'a' && c <= 'z') {
            return c - 'a' + 36;
        }
        return -1;
    }
}
