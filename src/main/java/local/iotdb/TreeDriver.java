package local.iotdb;

import java.net.URI;
import java.net.URISyntaxException;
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
    private static final String PREFIX = "jdbc:iotdb://";
    private final IoTDBDriver base = new IoTDBDriver();

    @Override
    public boolean acceptsURL(String url) {
        if (url == null || !url.startsWith(PREFIX)) {
            return false;
        }
        try {
            URI endpoint = new URI(url.substring("jdbc:".length()));
            String host = endpoint.getHost();
            String path = endpoint.getRawPath();
            // The upstream 0.13.4 URL parser accepts one host:port pair, without IPv6 literals.
            return host != null && host.indexOf(':') < 0
                    && endpoint.getPort() > 0 && endpoint.getPort() <= 65535
                    && endpoint.getRawUserInfo() == null && endpoint.getRawFragment() == null
                    && endpoint.getRawQuery() == null && (path.isEmpty() || path.equals("/"));
        } catch (URISyntaxException invalid) {
            return false;
        }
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
