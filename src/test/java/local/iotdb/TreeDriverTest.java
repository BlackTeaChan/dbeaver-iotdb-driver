package local.iotdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.Types;
import java.util.Arrays;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class TreeDriverTest {
    @Test
    void onlyAcceptsTheLocalProfile() throws SQLException {
        TreeDriver driver = new TreeDriver();
        String url = "jdbc:iotdb://127.0.0.1:6667";
        assertTrue(driver.acceptsURL(url));
        assertTrue(driver.acceptsURL(url + "/"));
        assertFalse(driver.acceptsURL(null));
        assertFalse(driver.acceptsURL(url + "?sql_dialect=tree"));
        assertFalse(driver.acceptsURL("jdbc:iotdb://127.0.0.1:6668"));
        assertNull(driver.connect("jdbc:iotdb://example.org:6667", new Properties()));
    }

    @Test
    void exposesStorageGroupsWithoutSchemas() throws SQLException {
        DatabaseMetaData metadata = browsingSession().getMetaData();
        try (ResultSet catalogs = metadata.getCatalogs()) {
            assertTrue(catalogs.next());
            assertEquals("root.demo", catalogs.getString("TABLE_CAT"));
            assertFalse(catalogs.next());
        }
        assertFalse(metadata.supportsSchemasInDataManipulation());
        assertTrue(metadata.supportsCatalogsInDataManipulation());
        try (ResultSet schemas = metadata.getSchemas();
             ResultSet filtered = metadata.getSchemas("root.demo", "%")) {
            assertEquals("TABLE_SCHEM", schemas.getMetaData().getColumnName(1));
            assertFalse(schemas.next());
            assertFalse(filtered.next());
        }
    }

    @Test
    void listsEveryDepthInOneCatalogWithoutLosingRepeatedNames() throws SQLException {
        DatabaseMetaData metadata = browsingSession().getMetaData();
        try (ResultSet tables = metadata.getTables("root.demo", null, "**", null)) {
            for (String path : Arrays.asList("line.a.meter.amps", "line.a.meter.volts",
                    "line.b.zone.rack.meter.volts", "meter.ready")) {
                assertTrue(tables.next());
                assertEquals("root.demo", tables.getString("TABLE_CAT"));
                assertNull(tables.getString("TABLE_SCHEM"));
                assertEquals(path, tables.getString("TABLE_NAME"));
                assertTrue(tables.getString("REMARKS").startsWith("root.demo." + path + " "));
            }
            assertFalse(tables.next());
        }
    }

    @Test
    void filtersTablesByCompleteRelativePathAndStorageGroup() throws SQLException {
        DatabaseMetaData metadata = browsingSession().getMetaData();
        try (ResultSet tables = metadata.getTables("root.demo", "", "meter.%", new String[]{"TABLE"})) {
            assertTrue(tables.next());
            assertEquals("meter.ready", tables.getString("TABLE_NAME"));
            assertFalse(tables.next());
        }
        try (ResultSet tables = metadata.getTables(null, "%", "line.%.meter.volts", null)) {
            assertTrue(tables.next());
            assertEquals("line.a.meter.volts", tables.getString("TABLE_NAME"));
            assertTrue(tables.next());
            assertEquals("line.b.zone.rack.meter.volts", tables.getString("TABLE_NAME"));
            assertFalse(tables.next());
        }
        try (ResultSet absent = metadata.getTables("root.other", null, "%", null);
             ResultSet schema = metadata.getTables("root.demo", "line", "%", null)) {
            assertFalse(absent.next());
            assertFalse(schema.next());
        }
    }

    @Test
    void exposesTimeAndMeasurementColumnsInOrder() throws SQLException {
        DatabaseMetaData metadata = browsingSession().getMetaData();
        try (ResultSet columns = metadata.getColumns("root.demo", null, "line.a.meter.volts", "%")) {
            assertTrue(columns.next());
            assertNull(columns.getString("TABLE_SCHEM"));
            assertEquals("line.a.meter.volts", columns.getString("TABLE_NAME"));
            assertEquals("Time", columns.getString("COLUMN_NAME"));
            assertEquals(Types.TIMESTAMP, columns.getInt("DATA_TYPE"));
            assertEquals(3, columns.getInt("DECIMAL_DIGITS"));
            assertTrue(columns.next());
            assertNull(columns.getString("TABLE_SCHEM"));
            assertEquals("root.demo.line.a.meter.volts", columns.getString("REMARKS"));
            assertEquals("volts", columns.getString("COLUMN_NAME"));
            assertEquals(Types.FLOAT, columns.getInt("DATA_TYPE"));
            assertFalse(columns.next());
        }
    }

    @Test
    void rejectsUpdatesBeforeDelegating() throws SQLException {
        Connection connection = browsingSession();
        assertTrue(connection.isReadOnly());
        assertSame(connection, connection.getMetaData().getConnection());
        assertThrows(SQLFeatureNotSupportedException.class, () -> connection.prepareStatement("DELETE FROM root.demo"));
        try (Statement statement = connection.createStatement()) {
            assertSame(connection, statement.getConnection());
            assertThrows(SQLFeatureNotSupportedException.class, () -> statement.execute("DROP DATABASE root.demo"));
            assertThrows(SQLFeatureNotSupportedException.class, () -> statement.executeUpdate("DELETE FROM root.demo"));
            assertThrows(SQLFeatureNotSupportedException.class, statement::executeBatch);
        }
    }

    // Only the native SHOW TIMESERIES result is needed to exercise the JDBC tree.
    private static Connection browsingSession() {
        Statement statement = JdbcProxy.wrap(Statement.class, (self, method, args) -> {
            switch (method.getName()) {
                case "executeQuery":
                    assertEquals("SHOW TIMESERIES", args[0]);
                    return MetadataRows.result("path alias storage_group data_type", Arrays.asList(
                            new Object[]{"root.demo.meter.ready", null, "root.demo", "BOOLEAN"},
                            new Object[]{"root.demo.line.b.zone.rack.meter.volts", null, "root.demo", "DOUBLE"},
                            new Object[]{"root.demo.line.a.meter.volts", null, "root.demo", "FLOAT"},
                            new Object[]{"root.demo.line.a.meter.amps", null, "root.demo", "DOUBLE"}));
                case "close":
                    return null;
                default:
                    throw new AssertionError(method);
            }
        });
        Connection raw = JdbcProxy.wrap(Connection.class, (self, method, args) -> {
            switch (method.getName()) {
                case "createStatement":
                    return statement;
                case "getMetaData":
                    return null;
                default:
                    throw new AssertionError(method);
            }
        });
        return TreeSession.open(raw);
    }
}
