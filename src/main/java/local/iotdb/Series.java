package local.iotdb;

import java.sql.SQLException;
import java.util.regex.Pattern;

/** One JDBC table per timeseries, named relative to its storage group. */
final class Series {
    static final String NODE = "[a-zA-Z0-9_\\p{IsHan}]+";
    private static final Pattern SIMPLE_PATH = Pattern.compile("root(?:[.]" + NODE + "){2,}");

    final String path;
    final String catalog;
    final String relativePath;
    final String device;
    final String sensor;
    final String typeName;
    final MeasurementType type;

    Series(String path, String catalog, String typeName) throws SQLException {
        if (catalog == null || path == null || !path.startsWith(catalog + ".") || path.endsWith(".")) {
            throw new SQLException("Missing storage group or measurement for timeseries.");
        }
        this.path = path;
        this.catalog = catalog;
        this.relativePath = path.substring(catalog.length() + 1);
        this.typeName = typeName;
        this.type = MeasurementType.from(typeName);

        int last = path.lastIndexOf('.');
        device = path.substring(0, last);
        sensor = path.substring(last + 1);
    }

    String sqlSensor(ServerVersion version) throws SQLException {
        if (!SIMPLE_PATH.matcher(path).matches()) {
            throw new SQLException("Use native IoTDB SQL for quoted path nodes.");
        }
        return version.supportsBackticks() ? "`" + sensor + "`" : sensor;
    }
}
