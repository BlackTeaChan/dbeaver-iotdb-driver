package local.iotdb;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** DBeaver may bind a typed grid value as text and an existing row key as a Timestamp. */
final class GridTime {
    private static final Pattern MILLIS = Pattern.compile("[+-]?[0-9]+");
    private static final Pattern DATE_TIME = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2})[ T](\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?)"
                    + "(?: ?(Z|(?:GMT)?[+-]\\d{2}:\\d{2}))?");
    private static final String EXPECTED =
            "Enter Time as yyyy-MM-dd HH:mm:ss[.SSS] or epoch milliseconds.";

    private GridTime() {
    }

    static long toMillis(Object value) throws SQLException {
        if (value instanceof Timestamp) {
            return ((Timestamp) value).getTime();
        }
        if (value instanceof Long || value instanceof Integer) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            return parse(((String) value).trim(), ZoneId.systemDefault());
        }
        throw new SQLException(EXPECTED, "22007");
    }

    static long parse(String text, ZoneId zone) throws SQLException {
        try {
            if (MILLIS.matcher(text).matches()) {
                return Long.parseLong(text);
            }
            Matcher match = DATE_TIME.matcher(text);
            if (!match.matches()) {
                throw new SQLException(EXPECTED, "22007");
            }
            LocalDateTime time = LocalDateTime.parse(match.group(1) + "T" + match.group(2));
            if (time.getNano() % 1_000_000 != 0) {
                throw new SQLException("Time must have millisecond precision.", "22007");
            }
            if (match.group(3) != null) {
                return time.atZone(ZoneId.of(match.group(3))).toInstant().toEpochMilli();
            }
            // A DST gap or overlap must not silently select a different point to overwrite.
            List<ZoneOffset> offsets = zone.getRules().getValidOffsets(time);
            if (offsets.size() != 1) {
                throw new SQLException("Time is skipped or ambiguous in " + zone + ". Specify a UTC offset.", "22007");
            }
            return time.toInstant(offsets.get(0)).toEpochMilli();
        } catch (NumberFormatException | DateTimeException invalid) {
            throw new SQLException(EXPECTED, "22007", invalid);
        }
    }
}
