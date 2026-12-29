package local.iotdb;

import java.lang.reflect.Method;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** IoTDB 0.13.4 reports Time as TIMESTAMP but normally returns a number from getObject. */
final class TimestampView {
    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS", Locale.ROOT);

    private TimestampView() {
    }

    static ResultSet wrap(ResultSet rows) throws SQLException {
        return wrap(rows, null, true);
    }

    static ResultSet wrap(ResultSet rows, Series series, boolean readOnly) throws SQLException {
        ResultSetMetaData metadata = rows.getMetaData();
        if (metadata == null || metadata.getColumnCount() == 0 || metadata.getColumnType(1) != Types.TIMESTAMP
                || !"Time".equalsIgnoreCase(metadata.getColumnLabel(1))) {
            return rows;
        }
        ResultSetMetaData view = timestampMetadata(metadata, metadata.getColumnCount() == 2 ? series : null, readOnly);
        return JdbcProxy.wrap(ResultSet.class, (self, method, args) -> {
            if (method.getName().equals("getMetaData")) {
                return view;
            }
            if (args != null && args.length > 0 && isTimeColumn(args[0])) {
                switch (method.getName()) {
                    case "getObject":
                    case "getTimestamp":
                    case "getString":
                    case "getNString":
                        return readTime(rows, method, args);
                    default:
                        break;
                }
            }
            return JdbcProxy.call(rows, method, args);
        });
    }

    private static boolean isTimeColumn(Object column) {
        return Integer.valueOf(1).equals(column) || "Time".equalsIgnoreCase(String.valueOf(column));
    }

    private static ResultSetMetaData timestampMetadata(ResultSetMetaData metadata, Series series,
                                                       boolean readOnly) {
        return JdbcProxy.wrap(ResultSetMetaData.class, (self, method, args) -> {
            if (args == null || args.length != 1 || !(args[0] instanceof Integer)) {
                return JdbcProxy.call(metadata, method, args);
            }
            int column = (int) args[0];
            if (column == 1) {
                switch (method.getName()) {
                    case "getColumnType":
                        return Types.TIMESTAMP;
                    case "getColumnTypeName":
                        return "TIMESTAMP";
                    case "getColumnClassName":
                        return Timestamp.class.getName();
                    case "getScale":
                        return 3;
                    case "getPrecision":
                    case "getColumnDisplaySize":
                        return 23;
                    default:
                        break;
                }
            }
            // The base driver reports different table names for Time and the value.
            // Both columns must identify the same virtual table for DBeaver to find its key.
            if (series != null && (column == 1 || column == 2)) {
                switch (method.getName()) {
                    case "getCatalogName":
                        return series.catalog;
                    case "getSchemaName":
                        return "";
                    case "getTableName":
                        return series.relativePath;
                    case "getColumnLabel":
                    case "getColumnName":
                        return column == 1 ? "Time" : series.sensor;
                    case "getColumnType":
                        return series.type.jdbc.getVendorTypeNumber();
                    case "getColumnTypeName":
                        return series.type.jdbc.getName();
                    case "isReadOnly":
                        return readOnly;
                    case "isWritable":
                        return !readOnly;
                    default:
                        break;
                }
            }
            return JdbcProxy.call(metadata, method, args);
        });
    }

    private static Object readTime(ResultSet rows, Method method, Object[] args) throws Throwable {
        Timestamp timestamp = rows.getTimestamp(1);
        if (timestamp == null || rows.wasNull()) {
            return null;
        }
        switch (method.getName()) {
            case "getTimestamp":
                return timestamp;
            case "getString":
            case "getNString":
                return DATE_TIME.format(timestamp.toLocalDateTime());
            default:
                if (args.length == 1 || args[1] == Timestamp.class || args[1] == Object.class) {
                    return timestamp;
                }
                if (args[1] == LocalDateTime.class) {
                    return timestamp.toLocalDateTime();
                }
                if (args[1] == Instant.class) {
                    return timestamp.toInstant();
                }
                if (args[1] == Long.class || args[1] == long.class) {
                    return timestamp.getTime();
                }
                if (args[1] == String.class) {
                    return DATE_TIME.format(timestamp.toLocalDateTime());
                }
                return JdbcProxy.call(rows, method, args);
        }
    }
}
