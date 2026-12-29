package local.iotdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TimestampViewTest {
    @ParameterizedTest
    @ValueSource(strings = {"000", "007", "120", "999"})
    void exposesMillisecondPrecisionWithoutChangingValues(String fraction) throws SQLException {
        String formatted = "2025-01-02 09:30:00." + fraction;
        Timestamp time = Timestamp.valueOf(formatted);
        try (ResultSet rows = data(time)) {
            assertEquals(3, rows.getMetaData().getScale(1));
            assertEquals(Timestamp.class.getName(), rows.getMetaData().getColumnClassName(1));
            assertTrue(rows.next());
            assertEquals(formatted, rows.getString("Time"));
            assertEquals(time, rows.getObject(1));
            assertEquals(time.toInstant(), rows.getObject(1, Instant.class));
            assertEquals(time.toLocalDateTime(), rows.getObject(1, LocalDateTime.class));
            assertEquals(time.getTime(), rows.getObject("Time", Long.class).longValue());
            assertEquals(42, rows.getObject(2));
        }
    }

    @Test
    void preservesNullTimestamps() throws SQLException {
        try (ResultSet rows = data(null)) {
            assertTrue(rows.next());
            assertNull(rows.getObject(1));
            assertTrue(rows.wasNull());
        }
    }

    @Test
    void leavesAggregateResultsUntouched() throws SQLException {
        try (ResultSet rows = MetadataRows.result("count:BIGINT", Collections.singletonList(new Object[]{42L}))) {
            assertSame(rows, TimestampView.wrap(rows));
            assertTrue(rows.next());
            assertEquals(42L, rows.getLong(1));
        }
    }

    private static ResultSet data(Timestamp time) throws SQLException {
        return TimestampView.wrap(MetadataRows.result("Time:TIMESTAMP value:INTEGER",
                Collections.singletonList(new Object[]{time, 42})));
    }
}
