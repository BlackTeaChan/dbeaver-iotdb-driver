package local.iotdb;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;
import org.apache.iotdb.jdbc.IoTDBDriver;

/** DBeaver entry point. IoTDB's JDBC driver handles transport and authentication. */
public final class TreeDriver implements Driver {
    private static final String LOCAL_URL = "jdbc:iotdb://127.0.0.1:6667";
    private final IoTDBDriver base = new IoTDBDriver();

    @Override
    public boolean acceptsURL(String url) {
        return LOCAL_URL.equals(url) || (LOCAL_URL + "/").equals(url);
    }

    @Override
    public Connection connect(String url, Properties properties) throws SQLException {
        if (!acceptsURL(url)) {
            return null;
        }

        Connection raw = base.connect(url, properties);
        if (raw == null) {
            return null;
        }
        try {
            return TreeSession.open(raw);
        } catch (RuntimeException | Error failure) {
            try {
                raw.close();
            } catch (SQLException closeError) {
                failure.addSuppressed(closeError);
            }
            throw failure;
        }
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties properties) throws SQLException {
        return base.getPropertyInfo(url, properties);
    }

    @Override
    public int getMajorVersion() {
        return base.getMajorVersion();
    }

    @Override
    public int getMinorVersion() {
        return base.getMinorVersion();
    }

    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return base.getParentLogger();
    }
}
