package local.iotdb;

import java.sql.SQLException;
import java.sql.Types;

/** One JDBC table per timeseries, named relative to its storage group. */
final class Series {
    final String path;
    final String catalog;
    final String relativePath;
    final String device;
    final String sensor;
    final String type;

    Series(String path, String catalog, String type) throws SQLException {
        if (catalog == null || path == null || !path.startsWith(catalog + ".") || path.endsWith(".")) {
            throw new SQLException("Missing storage group or measurement for timeseries.");
        }
        this.path = path;
        this.catalog = catalog;
        this.relativePath = path.substring(catalog.length() + 1);
        this.type = type;

        int last = path.lastIndexOf('.');
        device = path.substring(0, last);
        sensor = path.substring(last + 1);
    }

    int jdbcType() {
        switch (type) {
            case "DOUBLE":
                return Types.DOUBLE;
            case "FLOAT":
                return Types.FLOAT;
            case "BOOLEAN":
                return Types.BOOLEAN;
            case "INT32":
                return Types.INTEGER;
            case "INT64":
                return Types.BIGINT;
            default:
                return Types.VARCHAR;
        }
    }
}
