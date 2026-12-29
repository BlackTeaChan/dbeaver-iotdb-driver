package local.iotdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class ServerVersionTest {
    @Test
    void keepsServerAndDriverVersionsSeparateAndCachesPerConnection() throws SQLException {
        AtomicInteger calls = new AtomicInteger();
        Connection legacy = connection(calls, "0.12.6");
        DatabaseMetaData metadata = legacy.getMetaData();
        assertEquals("0.13.4", metadata.getDriverVersion());
        assertEquals(0, calls.get());
        assertEquals("0.12.6", metadata.getDatabaseProductVersion());
        assertEquals(0, metadata.getDatabaseMajorVersion());
        assertEquals(12, legacy.getMetaData().getDatabaseMinorVersion());
        assertEquals(1, calls.get());

        DatabaseMetaData newer = connection(calls, "0.13.4").getMetaData();
        assertEquals("0.13.4", newer.getDatabaseProductVersion());
        assertEquals(13, newer.getDatabaseMinorVersion());
        assertEquals(2, calls.get());
        assertEquals("0.12.6", metadata.getDatabaseProductVersion());
    }

    @Test
    void failedLookupDoesNotExposeTheDriverVersionOrPoisonTheCache() throws SQLException {
        DatabaseMetaData metadata = connection(new AtomicInteger(), null, "0.12.6").getMetaData();
        assertEquals("UNKNOWN", metadata.getDatabaseProductVersion());
        assertEquals("0.12.6", metadata.getDatabaseProductVersion());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "unknown", "0", "0.x.6", "0.123456789012.3"})
    void handlesMissingAndMalformedVersions(String text) {
        assertSame(ServerVersion.UNKNOWN, ServerVersion.parse(text));
        assertFalse(ServerVersion.UNKNOWN.supportsBackticks());
    }

    @Test
    void keepsVersionSuffixWhenSelectingTheSqlDialect() {
        ServerVersion version = ServerVersion.parse(" 0.12.6-SNAPSHOT ");
        assertEquals("0.12.6-SNAPSHOT", version.product);
        assertFalse(version.supportsBackticks());
        assertTrue(ServerVersion.parse("0.13.4").supportsBackticks());
    }

    // A plain JDBC connection exercises the SQL fallback without a running IoTDB server.
    private static Connection connection(AtomicInteger calls, String... versions) {
        DatabaseMetaData delegate = JdbcProxy.wrap(DatabaseMetaData.class, (self, method, args) -> {
            if (method.getName().equals("getDriverVersion") || method.getName().equals("getDatabaseProductVersion")) {
                return "0.13.4";
            }
            throw new AssertionError(method);
        });
        Connection raw = JdbcProxy.wrap(Connection.class, (self, method, args) -> {
            switch (method.getName()) {
                case "getMetaData":
                    return delegate;
                case "createStatement":
                    return JdbcProxy.wrap(Statement.class, (statement, op, sql) -> {
                        if (op.getName().equals("close")) {
                            return null;
                        }
                        assertEquals("executeQuery", op.getName());
                        assertEquals("SHOW VERSION", sql[0]);
                        String version = versions[calls.getAndIncrement() % versions.length];
                        if (version == null) {
                            throw new SQLException("Version unavailable");
                        }
                        return MetadataRows.result("version", Collections.singletonList(new Object[]{version}));
                    });
                default:
                    throw new AssertionError(method);
            }
        });
        return TreeSession.open(raw);
    }
}
