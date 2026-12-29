package local.iotdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class GridWriteTest {
    private static final String TABLE = "`root.demo`.`line.dev.s0`";
    private static final String INSERT = "INSERT INTO " + TABLE + " (`Time`, s0) VALUES (?, ?)";
    private static final String UPDATE = "UPDATE " + TABLE + " SET s0=? WHERE Time=?";

    private final List<String> events = new ArrayList<>();
    private final List<String> setters = new ArrayList<>();

    @ParameterizedTest
    @ValueSource(strings = {"0.12.6", "0.13.4"})
    void insertsDBeaverTextTimeAndDecimalIntoFloatSeries(String version) throws SQLException {
        try (PreparedStatement insert = session(version, "FLOAT").prepareStatement(INSERT)) {
            insert.setString(1, "2026-12-29 00:00:00");
            insert.setBigDecimal(2, new BigDecimal("123.456"));
            insert.executeUpdate();
            assertEquals(Arrays.asList("setLong", "setFloat"), setters);
            assertEquals("1=" + Timestamp.valueOf("2026-12-29 00:00:00").getTime(), events.get(1));
            assertEquals("2=123.456", events.get(2));
            assertEquals("executeUpdate", events.get(3));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "INT32, 2147483647.00, setInt, 2147483647",
            "INT64, 9223372036854775807, setLong, 9223372036854775807",
            "FLOAT, 1.25E+1, setFloat, 12.5",
            "DOUBLE, -123.456789123456, setDouble, -123.456789123456"
    })
    void convertsDecimalObjectUpdatesToNativeSetters(String type, String input, String method, String expected)
            throws SQLException {
        try (PreparedStatement update = session("0.13.4", type).prepareStatement(UPDATE)) {
            update.setObject(1, new BigDecimal(input), Types.DECIMAL);
            update.setTimestamp(2, new Timestamp(123));
            update.executeUpdate();
            assertEquals(Arrays.asList(method, "setLong"), setters);
            assertEquals("2=" + expected, events.get(1));
            assertEquals("1=123", events.get(2));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "INT32, 123.456", "INT32, 2147483648", "INT64, -9223372036854775809", "INT64, -0.5",
            "FLOAT, 1e39", "FLOAT, 1e-50", "DOUBLE, -1e309", "DOUBLE, 1e-400"
    })
    void rejectsFractionalIntegersAndOutOfRangeDecimalsBeforeBinding(String type, String value) throws SQLException {
        try (PreparedStatement update = session("0.12.6", type).prepareStatement(UPDATE)) {
            SQLException error = assertThrows(SQLException.class, () -> update.setBigDecimal(1, new BigDecimal(value)));
            assertEquals("22003", error.getSQLState());
            assertTrue(setters.isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.12.6", "0.13.4"})
    void insertsManuallyEnteredGridTimeAsEpochMilliseconds(String version) throws SQLException {
        try (PreparedStatement insert = session(version, "DOUBLE").prepareStatement(INSERT)) {
            insert.setString(1, "2026-12-29 00:00:00");
            insert.setDouble(2, 123.456);
            insert.executeUpdate();
            assertEquals("1=" + Timestamp.valueOf("2026-12-29 00:00:00").getTime(), events.get(1));
            assertEquals("2=123.456", events.get(2));
            assertEquals("executeUpdate", events.get(3));
        }
    }

    @Test
    void convertsTextKeysForUpdatesAndRejectsInvalidTimesBeforeBinding() throws SQLException {
        String sql = "UPDATE " + TABLE + " SET s0=? WHERE `Time`=?";
        try (PreparedStatement update = session("0.13.4", "DOUBLE").prepareStatement(sql)) {
            update.setDouble(1, 123.456);
            SQLException error = assertThrows(SQLException.class, () -> update.setString(2, "2026-02-29 00:00:00"));
            assertEquals("22007", error.getSQLState());
            assertEquals(2, events.size());
            update.setObject(2, " 1970-01-01 08:00:00.007 GMT+08:00 ");
            assertEquals("1=7", events.get(2));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.12.6", "0.13.4"})
    void bindsOneMeasurementAndItsExactTimestamp(String version) throws SQLException {
        Connection connection = session(version, "INT32");
        String sensor = version.equals("0.12.6") ? "s0" : "`s0`";
        String insert = "INSERT INTO root.demo.line.dev(time," + sensor + ") VALUES (?,?)";
        try (PreparedStatement add = connection.prepareStatement(
                "INSERT INTO " + TABLE + " (`Time`,s0) VALUES (?,?)", Statement.NO_GENERATED_KEYS)) {
            add.setTimestamp(1, new Timestamp(1700000000123L));
            add.setInt(2, 10);
            add.executeUpdate();
            assertEquals(Arrays.asList(insert, "1=1700000000123", "2=10", "executeUpdate"), events);
        }
        events.clear();
        try (PreparedStatement update = connection.prepareStatement("UPDATE " + TABLE + " SET s0=? WHERE `Time`=?")) {
            update.setInt(1, 11);
            update.setObject(2, new Timestamp(123));
            update.executeUpdate();
            assertEquals(Arrays.asList(insert, "2=11", "1=123", "executeUpdate"), events);
        }
        events.clear();
        try (PreparedStatement delete = connection.prepareStatement("DELETE FROM " + TABLE + " WHERE Time = ?")) {
            delete.setLong(1, 123);
            delete.executeUpdate();
            assertEquals(Arrays.asList("DELETE FROM root.demo.line.dev." + sensor + " WHERE time = ?",
                    "1=123", "executeUpdate"), events);
        }
    }

    @Test
    void quotesSimpleTextAndRejectsUnsupportedBindings() throws SQLException {
        Connection connection = session("0.13.4", "TEXT");
        try (PreparedStatement add = connection.prepareStatement(
                "INSERT INTO " + TABLE + " (s0,Time) VALUES (?,?)")) {
            add.setString(1, "测点 A");
            add.setLong(2, 12L);
            assertEquals("2='测点 A'", events.get(1));
            assertEquals("1=12", events.get(2));
            assertThrows(SQLException.class, () -> add.setString(1, "don't"));
            assertThrows(SQLException.class, () -> add.setObject(1, "a\\b"));
            assertThrows(SQLException.class, () -> add.setString(2, "yesterday"));
            assertThrows(SQLException.class, () -> add.setNull(1, Types.VARCHAR));
            assertThrows(SQLException.class, () -> add.setObject(1, null));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "BOOLEAN, BOOLEAN, true, setBoolean",
            "INT32, INTEGER, 37, setInt",
            "INT64, BIGINT, 1700000000123, setLong",
            "FLOAT, FLOAT, 3.25, setFloat",
            "DOUBLE, DOUBLE, -12.5, setDouble",
            "TEXT, VARCHAR, sample, setString"
    })
    void matchesGridSettersToColumnMetadata(String type, JDBCType jdbc, String value, String setter)
            throws SQLException {
        Connection connection = session("0.13.4", type);
        assertMeasurementColumn(connection, type, jdbc);
        try (PreparedStatement update = connection.prepareStatement(UPDATE)) {
            update.setString(1, value);
            assertEquals(Collections.singletonList(setter), setters);
            assertEquals("2=" + (jdbc == JDBCType.VARCHAR ? "'" + value + "'" : value), events.get(1));
        }
    }

    @Test
    void keepsUnknownTypesVisibleWithoutGuessingHowToWriteThem() throws SQLException {
        Connection connection = session("0.13.4", "FUTURE_TYPE");
        assertMeasurementColumn(connection, "FUTURE_TYPE", JDBCType.VARCHAR);
        try (PreparedStatement update = connection.prepareStatement(UPDATE)) {
            assertThrows(SQLFeatureNotSupportedException.class, () -> update.setString(1, "42"));
            assertTrue(setters.isEmpty());
        }
    }

    private static void assertMeasurementColumn(Connection connection, String type, JDBCType jdbc) throws SQLException {
        try (ResultSet columns = connection.getMetaData().getColumns("root.demo", null, "line.dev.s0", "s0")) {
            assertTrue(columns.next());
            assertEquals(type, columns.getString("TYPE_NAME"));
            assertEquals(jdbc.getVendorTypeNumber().intValue(), columns.getInt("DATA_TYPE"));
            assertFalse(columns.next());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"INT32", "INT64", "FLOAT", "DOUBLE", "BOOLEAN"})
    void rejectsInvalidValuesFromTheGenericTextEditor(String type) throws SQLException {
        try (PreparedStatement update = session("0.13.4", type).prepareStatement(UPDATE)) {
            assertThrows(SQLException.class, () -> update.setString(1, "1, 2"));
            assertThrows(SQLException.class, () -> update.setString(1, "not a value"));
        }
    }

    @Test
    void rejectsBroadOrAmbiguousGridWrites() {
        Connection connection = session("0.13.4", "INT32");
        for (String sql : Arrays.asList("DELETE FROM " + TABLE, "DELETE FROM " + TABLE + " WHERE Time > ?",
                "UPDATE " + TABLE + " SET Time=? WHERE Time=?", "UPDATE " + TABLE + " SET s1=? WHERE Time=?",
                "UPDATE " + TABLE + " SET s0=? WHERE Time=? OR Time=?",
                "UPDATE " + TABLE + " SET `s0=? WHERE Time=?",
                "DELETE FROM " + TABLE + " WHERE Time`=?",
                "INSERT INTO " + TABLE + " (s0) VALUES (?)",
                "DELETE FROM `root.elsewhere`.`line.dev.s0` WHERE Time=?")) {
            assertThrows(SQLException.class, () -> connection.prepareStatement(sql), sql);
        }
        assertTrue(events.isEmpty());
    }

    @Test
    void onlyMarksSingleSeriesPreviewsWritableOnTheCurrentStatement() throws SQLException {
        ResultSetMetaData columns = JdbcProxy.wrap(ResultSetMetaData.class, (self, method, args) -> {
            switch (method.getName()) {
                case "getColumnCount":
                    return 2;
                case "getColumnType":
                    return Types.TIMESTAMP;
                case "getColumnLabel":
                    return "Time";
                case "isReadOnly":
                    return true;
                case "isWritable":
                    return false;
                default:
                    throw new AssertionError(method);
            }
        });
        ResultSet rows = JdbcProxy.wrap(ResultSet.class, (self, method, args) -> {
            if (method.getName().equals("getMetaData")) {
                return columns;
            }
            throw new AssertionError(method);
        });
        Connection connection = session("0.13.4", "INT32", rows);
        try (Statement s = connection.createStatement()) {
            assertTrue(s.execute("SELECT * FROM " + TABLE));
            ResultSetMetaData preview = s.getResultSet().getMetaData();
            assertTrue(preview.isWritable(2));
            for (int column = 1; column <= 2; column++) {
                assertEquals("root.demo", preview.getCatalogName(column));
                assertEquals("", preview.getSchemaName(column));
                assertEquals("line.dev.s0", preview.getTableName(column));
            }
            assertEquals("Time", preview.getColumnName(1));
            assertEquals("s0", preview.getColumnName(2));
            assertEquals(Types.INTEGER, preview.getColumnType(2));
            assertTrue(s.executeQuery("SELECT s0 FROM root.demo.line.dev").getMetaData().isReadOnly(2));
            connection.setReadOnly(true);
            assertTrue(s.executeQuery("SELECT * FROM " + TABLE).getMetaData().isReadOnly(2));
        }
    }

    @Test
    void enforcesReadOnlyEvenAfterPreparingAndRefreshesMetadataAfterWrite() throws SQLException {
        Connection connection = session("0.13.4", "INT32");
        String sql = "INSERT INTO root.demo.line.dev(time,s0) VALUES (?,?)";
        try (PreparedStatement add = connection.prepareStatement(sql)) {
            assertEquals(sql, events.get(0));
            assertTrue(connection.getMetaData().getColumns("root.demo", null, "line.dev.s0", "%").next());
            add.addBatch();
            connection.setReadOnly(true);
            assertEquals("25006", assertThrows(SQLException.class, add::executeBatch).getSQLState());
            assertEquals("25006", assertThrows(SQLException.class, add::executeUpdate).getSQLState());
            assertThrows(SQLException.class, add::addBatch);
            connection.setReadOnly(false);
            add.executeUpdate();
            assertFalse(connection.getMetaData().getColumns("root.demo", null, "line.dev.s0", "%").next());
        }
    }

    private Connection session(String version, String type) {
        return session(version, type, null);
    }

    private Connection session(String version, String type, ResultSet data) {
        Statement query = JdbcProxy.wrap(Statement.class, (self, method, args) -> {
            if (method.getName().equals("close")) {
                return null;
            }
            if (method.getName().equals("execute")) {
                return true;
            }
            if (method.getName().equals("getResultSet") || ((String) args[0]).startsWith("SELECT ")) {
                return data;
            }
            if ("SHOW VERSION".equals(args[0])) {
                return MetadataRows.result("version", Collections.singletonList(new Object[]{version}));
            }
            assertEquals("SHOW TIMESERIES", args[0]);
            if (events.contains("executeUpdate")) {
                return MetadataRows.empty("path alias storage_group data_type");
            }
            return MetadataRows.result("path alias storage_group data_type", Collections.singletonList(
                    new Object[]{"root.demo.line.dev.s0", null, "root.demo", type}));
        });
        PreparedStatement write = JdbcProxy.wrap(PreparedStatement.class, (self, method, args) -> {
            switch (method.getName()) {
                case "close":
                case "addBatch":
                    return null;
                case "executeUpdate":
                    events.add("executeUpdate");
                    return 0;
                case "setInt":
                case "setLong":
                case "setFloat":
                case "setDouble":
                case "setString":
                case "setBoolean":
                    setters.add(method.getName());
                    events.add(args[0] + "=" + args[1]);
                    return null;
                default:
                    throw new AssertionError("Unsupported IoTDB setter: " + method);
            }
        });
        return TreeSession.open(JdbcProxy.wrap(Connection.class, (self, method, args) -> {
            switch (method.getName()) {
                case "getMetaData":
                    return null;
                case "createStatement":
                    return query;
                case "prepareStatement":
                    assertEquals(1, args.length);
                    events.add((String) args[0]);
                    return write;
                default:
                    throw new AssertionError(method);
            }
        }));
    }
}
