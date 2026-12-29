package local.iotdb;

import java.sql.SQLException;
import java.sql.Types;

/** The catalog, schema and table DBeaver displays for one IoTDB timeseries. */
final class Series {
    private static final String DIRECT = "直属测点";

    final String path;
    final String catalog;
    final String folder;
    final String leaf;
    final String device;
    final String sensor;
    final String type;

    Series(String path, String catalog, String type) throws SQLException {
        if (catalog == null || path == null || !path.startsWith(catalog + ".") || path.endsWith(".")) {
            throw new SQLException("Missing storage group or measurement for timeseries.");
        }
        this.path = path;
        this.catalog = catalog;
        this.type = type;

        int last = path.lastIndexOf('.');
        device = path.substring(0, last);
        sensor = path.substring(last + 1);

        // Preserve device.measurement as one leaf. Deeper folders share a dotted schema name.
        int boundary = device.lastIndexOf('.');
        boolean direct = boundary <= catalog.length();
        folder = direct ? DIRECT : device.substring(catalog.length() + 1, boundary);
        leaf = path.substring(direct ? catalog.length() + 1 : boundary + 1);
    }

    boolean matchesName(String name) {
        return name.equals(leaf) || name.equals(folder + "." + leaf)
                || name.equals(catalog + "." + folder + "." + leaf);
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
