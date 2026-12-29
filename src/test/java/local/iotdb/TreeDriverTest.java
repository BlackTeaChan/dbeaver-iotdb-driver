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
import java.sql.Statement;
import java.sql.Types;
import java.util.Arrays;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class TreeDriverTest {
    @Test
    void acceptsLocalAndRemoteEndpointsWithExplicitPorts() throws SQLException {
        TreeDriver driver = new TreeDriver();
        String url = "jdbc:iotdb://127.0.0.1:6667";
        assertTrue(driver.acceptsURL(url));
        assertTrue(driver.acceptsURL(url + "/"));
        assertFalse(driver.acceptsURL(null));
        assertFalse(driver.acceptsURL(url + "?sql_dialect=tree"));
        assertTrue(driver.acceptsURL("jdbc:iotdb://127.0.0.1:6668"));
        assertTrue(driver.acceptsURL("jdbc:iotdb://example.org:6667/"));
        assertTrue(driver.acceptsURL("jdbc:iotdb://node-a:12345"));
        assertTrue(driver.acceptsURL("jdbc:iotdb://192.0.2.15:1"));
        assertTrue(driver.acceptsURL("jdbc:iotdb://localhost:65535/"));
        for (String invalid : Arrays.asList("jdbc:iotdb://:6667", "jdbc:iotdb://example.org",
                "jdbc:iotdb://host:0", "jdbc:iotdb://host:65536", "jdbc:iotdb://host:123/extra",
                "jdbc:iotdb://bad host:6667/", "jdbc:iotdb://user@host:6667", "jdbc:mysql://host:6667")) {
            assertFalse(driver.acceptsURL(invalid), invalid);
            assertNull(driver.connect(invalid, new Properties()));
        }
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
    void usesTimeAsTheUniqueKeyOfOneMeasurement() throws SQLException {
        DatabaseMetaData metadata = browsingSession().getMetaData();
        try (ResultSet keys = metadata.getPrimaryKeys("root.demo", null, "line.a.meter.volts")) {
            assertTrue(keys.next());
            assertEquals("Time", keys.getString("COLUMN_NAME"));
            assertEquals(1, keys.getShort("KEY_SEQ"));
            assertFalse(keys.next());
        }
    }

    @Test
    void supportsExplicitReadOnlyMode() throws SQLException {
        Connection connection = browsingSession();
        assertFalse(connection.isReadOnly());
        assertFalse(connection.getMetaData().isReadOnly());
        connection.setReadOnly(true);
        assertTrue(connection.isReadOnly());
        assertTrue(connection.getMetaData().isReadOnly());
        assertSame(connection, connection.getMetaData().getConnection());
        assertThrows(SQLException.class, () -> connection.prepareStatement("DELETE FROM root.demo"));
        try (Statement statement = connection.createStatement()) {
            assertSame(connection, statement.getConnection());
            assertThrows(SQLException.class, () -> statement.execute("DROP DATABASE root.demo"));
            assertThrows(SQLException.class, () -> statement.executeUpdate("DELETE FROM root.demo"));
            assertThrows(SQLException.class, () -> statement.addBatch("DELETE FROM root.demo"));
            assertThrows(SQLException.class, () -> statement.execute("SELECT * INTO root.dest FROM root.demo"));
            assertThrows(SQLException.class, () -> statement.execute("SHOW TIMESERIES; DROP USER demo"));
            assertThrows(SQLException.class, statement::executeBatch);
            try (ResultSet rows = statement.executeQuery("SHOW TIMESERIES")) {
                assertTrue(rows.next());
            }
        }
        connection.setReadOnly(false);
        assertFalse(connection.isReadOnly());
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
