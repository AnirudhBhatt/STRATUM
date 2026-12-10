package com.stratum.common.id;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.UUID;

/**
 * Generates RFC 9562 UUIDv7 identifiers: 48-bit Unix millisecond timestamp followed by random bits.
 * Time-ordered ids keep B-tree inserts append-mostly and make ids sortable by creation time,
 * while still being generated in the application so they are known before the row is written.
 */
public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();

    private Ids() {
    }

    public static UUID uuidV7() {
        return uuidV7(Clock.systemUTC().millis());
    }

    static UUID uuidV7(long epochMillis) {
        byte[] random = new byte[10];
        RANDOM.nextBytes(random);

        long msb = (epochMillis & 0xFFFF_FFFF_FFFFL) << 16;      // 48-bit timestamp
        msb |= 0x7000L;                                          // version 7
        msb |= ((random[0] & 0x0FL) << 8) | (random[1] & 0xFFL); // 12 random bits

        long lsb = 0x8000_0000_0000_0000L;                       // IETF variant (10xx)
        lsb |= (random[2] & 0x3FL) << 56;
        for (int i = 3; i < 10; i++) {
            lsb |= (random[i] & 0xFFL) << (8 * (9 - i));
        }
        return new UUID(msb, lsb);
    }

    /** Human-friendly reference such as {@code STR-7K2M9QX4}, Crockford base32 without ambiguous letters. */
    public static String transactionReference() {
        StringBuilder sb = new StringBuilder("STR-");
        for (int i = 0; i < 8; i++) {
            sb.append(CROCKFORD[RANDOM.nextInt(CROCKFORD.length)]);
        }
        return sb.toString();
    }
}
