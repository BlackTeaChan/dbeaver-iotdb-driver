package local.iotdb;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.iotdb.jdbc.IoTDBConnection;
import org.apache.iotdb.service.rpc.thrift.ServerProperties;
import org.apache.thrift.TException;

/** The JDBC 0.13.4 metadata reports its own JAR version for both the client and the server. */
final class ServerVersion {
    private static final Pattern VERSION = Pattern.compile("^[vV]?([0-9]{1,9})[.]([0-9]{1,9})(?:[.\\-+ ].*)?$");
    static final ServerVersion UNKNOWN = new ServerVersion("UNKNOWN", 0, 0);

    final String product;
    final int major;
    final int minor;

    private ServerVersion(String product, int major, int minor) {
        this.product = product;
        this.major = major;
        this.minor = minor;
    }

    boolean supportsBackticks() {
        return major > 0 || minor >= 13;
    }

    static ServerVersion parse(String value) {
        String text = value == null ? "" : value.trim();
        Matcher match = VERSION.matcher(text);
        if (!match.matches()) {
            return UNKNOWN;
        }
        return new ServerVersion(text, Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)));
    }

    static ServerVersion read(Connection raw) {
        if (raw instanceof IoTDBConnection) {
            try {
                ServerProperties properties = ((IoTDBConnection) raw).getServerProperties();
                ServerVersion version = parse(properties == null ? null : properties.getVersion());
                if (version != UNKNOWN) {
                    return version;
                }
            } catch (TException unavailable) {
                // Older servers may only expose the version through SQL.
            }
        }

        try (Statement statement = raw.createStatement();
             ResultSet result = statement.executeQuery("SHOW VERSION")) {
            return result.next() ? parse(result.getString(1)) : UNKNOWN;
        } catch (SQLException unavailable) {
            // A connection without permission to inspect the version can still browse data.
            return UNKNOWN;
        }
    }
}
