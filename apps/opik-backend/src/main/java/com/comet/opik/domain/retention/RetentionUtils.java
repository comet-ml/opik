package com.comet.opik.domain.retention;

import com.comet.opik.infrastructure.db.ClickHouseErrorCodes;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import java.time.Instant;
import java.util.UUID;

@UtilityClass
public class RetentionUtils {

    /**
     * Compute the workspace_id range for the given fraction.
     * Splits the UUID hex space (00000000... to ffffffff...) into N equal ranges. The last range has no end, so it
     * also holds the workspace ids above the hex space (some are not hex UUIDs): no sentinel such as '~' works as an
     * end, as utf8mb4_0900_ai_ci sorts punctuation before digits and letters.
     *
     * @return String[2]: [rangeStart, rangeEnd), rangeEnd null for the last fraction
     */
    public static String[] computeWorkspaceRange(int fraction, int totalFractions) {
        long maxVal = 0xFFFFFFFFL + 1; // 2^32
        long rangeSize = maxVal / totalFractions;

        long start = fraction * rangeSize;
        long end = (fraction == totalFractions - 1) ? maxVal : (fraction + 1) * rangeSize;

        String rangeStart = String.format("%08x", start);
        String rangeEnd = (end >= maxVal) ? null : String.format("%08x", end);

        return new String[]{rangeStart, rangeEnd};
    }

    /**
     * Extracts the Unix epoch timestamp in milliseconds from a UUIDv7's MSB (top 48 bits = epoch millis).
     *
     * @param uuid the UUIDv7 instance
     * @return the extracted timestamp as Instant
     */
    public static Instant extractInstant(@NonNull UUID uuid) {
        // Get the 64 most significant bits.
        var msb = uuid.getMostSignificantBits();
        // The top 48 bits represent the timestamp.
        var timestampMillis = msb >>> 16;
        return Instant.ofEpochMilli(timestampMillis);
    }

    /**
     * Compare two UUID v7 values by their MSB (timestamp portion).
     */
    public static int compareUUID(UUID a, UUID b) {
        return Long.compareUnsigned(a.getMostSignificantBits(), b.getMostSignificantBits());
    }

    /**
     * Check if an exception chain contains a ClickHouse TOO_MANY_ROWS error (Code 158).
     * Used when estimation queries hit the max_rows_to_read profile limit.
     */
    public static boolean isTooManyRowsException(Throwable t) {
        while (t != null) {
            String msg = t.getMessage();
            if (msg != null && msg.contains("Code: " + ClickHouseErrorCodes.TOO_MANY_ROWS)) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }
}
