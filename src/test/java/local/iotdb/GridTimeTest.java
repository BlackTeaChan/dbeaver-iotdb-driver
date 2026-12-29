package local.iotdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class GridTimeTest {
    @ParameterizedTest
    @CsvSource({
            "2026-12-29 00:00:00, 2026-12-28T16:00:00Z",
            "2026-12-29 00:00:00.007, 2026-12-28T16:00:00.007Z",
            "2026-12-29 00:00:00.12, 2026-12-28T16:00:00.120Z",
            "2026-12-29 00:00:00.1 GMT+08:00, 2026-12-28T16:00:00.100Z",
            "2026-12-29T00:00:00.123Z, 2026-12-29T00:00:00.123Z",
            "2026-12-29 00:00:00.123000-05:00, 2026-12-29T05:00:00.123Z",
            "1970-01-01 08:00:00, 1970-01-01T00:00:00Z",
            "0, 1970-01-01T00:00:00Z",
            "-1, 1969-12-31T23:59:59.999Z",
            "1700000000123, 2023-11-14T22:13:20.123Z"
    })
    void resolvesClientTimeAndExplicitOffsets(String text, String expected) throws SQLException {
        assertEquals(Instant.parse(expected).toEpochMilli(), GridTime.parse(text, ZoneId.of("Asia/Shanghai")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "2026-12-29", "2026-02-29 01:02:03", "2026-12-29 24:00:00",
            "2026-12-29 00:00:00.0001", "2026-12-29 00:00:00 GMT+25:00", "9223372036854775808",
            "2026-12-29 00:00:00; DELETE FROM root.demo", "2026-03-08 02:30:00", "2026-11-01 01:30:00"})
    void rejectsInvalidOrAmbiguousKeys(String value) {
        SQLException error = assertThrows(SQLException.class,
                () -> GridTime.parse(value, ZoneId.of("America/New_York")));
        assertEquals("22007", error.getSQLState());
    }
}
