package com.openjiuwen.common.id;

import java.math.BigInteger;
import java.security.SecureRandom;

/** 26位Crockford Base32 ULID，供写对象之前就需要确定主键的业务使用。 */
public final class UlidGenerator {
    private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();
    private UlidGenerator() { }

    /** 48位毫秒时间加80位随机数，不保证同一毫秒内的单调顺序。 */
    public static String next() {
        byte[] bytes = new byte[16]; RANDOM.nextBytes(bytes);
        long time = System.currentTimeMillis();
        for (int i = 5; i >= 0; i--) { bytes[i] = (byte) time; time >>>= 8; }
        BigInteger value = new BigInteger(1, bytes);
        char[] result = new char[26];
        for (int i = 25; i >= 0; i--) { result[i] = ALPHABET[value.intValue() & 31]; value = value.shiftRight(5); }
        return new String(result);
    }
}
