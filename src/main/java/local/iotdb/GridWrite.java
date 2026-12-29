package local.iotdb;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Timestamp;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Map DBeaver's parameterized single-series edits to native IoTDB writes. */
final class GridWrite {
    private static final String NODE = "[a-zA-Z0-9_\\p{IsHan}]+";
    private static final String PATH = NODE + "(?:[.]" + NODE + ")*";
    private static final Pattern TARGET = Pattern.compile(
            "(?is)^\\s*(INSERT\\s+INTO|UPDATE|DELETE\\s+FROM)\\s+`(root[.]" + PATH
                    + ")`[.](?:`(" + PATH + ")`|(" + NODE + "))\\s*(.*?)\\s*;?\\s*$");
    private static final String COLUMN = "(`?" + NODE + "`?)";
    private static final String TIME_KEY = "(?i:WHERE\\s+`?Time`?\\s*=\\s*\\?)";
    private static final Pattern INSERT = Pattern.compile("\\(\\s*" + COLUMN + "\\s*,\\s*" + COLUMN
            + "\\s*\\)\\s*(?i:VALUES)\\s*\\(\\s*\\?\\s*,\\s*\\?\\s*\\)");
    private static final Pattern UPDATE = Pattern.compile("(?i:SET)\\s+" + COLUMN + "\\s*=\\s*\\?\\s+" + TIME_KEY);

    final String sql;
    private final int timeIndex;
    private final String type;

    private GridWrite(String sql, int timeIndex, String type) {
        this.sql = sql;
        this.timeIndex = timeIndex;
        this.type = type;
    }

    static GridWrite parse(String sql, TreeMetadata metadata) throws SQLException {
        Matcher target = TARGET.matcher(sql);
        if (!target.matches()) {
            return null;
        }
        String table = target.group(3) == null ? target.group(4) : target.group(3);
        for (Series series : metadata.currentSeries()) {
            if (series.catalog.equals(target.group(2)) && series.relativePath.equals(table)) {
                return plan(target.group(1), target.group(5), series, metadata.serverVersion());
            }
        }
        throw new SQLException("Unknown series. Refresh the storage group before editing.");
    }

    static GridWrite plan(String operation, String clause, Series series, ServerVersion version) throws SQLException {
        String sensor = version.supportsBackticks() ? "`" + series.sensor + "`" : series.sensor;
        String insert = "INSERT INTO " + series.device + "(time," + sensor + ") VALUES (?,?)";
        switch (Character.toUpperCase(operation.charAt(0))) {
            case 'I':
                Matcher columns = INSERT.matcher(clause);
                if (columns.matches()) {
                    String first = unquote(columns.group(1));
                    String second = unquote(columns.group(2));
                    if ("Time".equalsIgnoreCase(first) && series.sensor.equals(second)) {
                        return new GridWrite(insert, 1, series.type);
                    }
                    if ("Time".equalsIgnoreCase(second) && series.sensor.equals(first)) {
                        return new GridWrite(insert, 2, series.type);
                    }
                }
                break;
            case 'U':
                Matcher update = UPDATE.matcher(clause);
                if (update.matches() && series.sensor.equals(unquote(update.group(1)))) {
                    return new GridWrite(insert, 2, series.type);
                }
                break;
            case 'D':
                if (clause.matches(TIME_KEY)) {
                    return new GridWrite("DELETE FROM " + series.device + "." + sensor + " WHERE time = ?", 1, null);
                }
                break;
            default:
                break;
        }
        throw new SQLFeatureNotSupportedException("Grid edits require one measurement and an exact Time key.");
    }

    private static String unquote(String column) {
        return column.replace("`", "");
    }

    PreparedStatement bind(PreparedStatement statement) {
        return JdbcProxy.wrap(PreparedStatement.class, (self, method, args) -> {
            if (method.getName().startsWith("set") && args != null && args.length >= 2 && args[0] instanceof Integer) {
                int index = (int) args[0];
                if (index < 1 || index > (type == null ? 1 : 2)
                        || args[1] == null || method.getName().equals("setNull")) {
                    throw new SQLException("Specify a non-null time and value, or delete the point.");
                }
                // UPDATE binds the value before the key. IoTDB requires time first in INSERT.
                if (index == timeIndex) {
                    if (args[1] instanceof Timestamp) {
                        statement.setLong(1, ((Timestamp) args[1]).getTime());
                    } else if (args[1] instanceof Long || args[1] instanceof Integer) {
                        statement.setLong(1, ((Number) args[1]).longValue());
                    } else {
                        throw new SQLException("Expected a timestamp or epoch milliseconds.");
                    }
                    return null;
                }
                if (args[1] instanceof String) {
                    bindString(statement, (String) args[1]);
                    return null;
                }
                if ("TEXT".equals(type) || !(args[1] instanceof Number || args[1] instanceof Boolean)) {
                    throw new SQLException("Use native IoTDB SQL for this value.");
                }
                args[0] = 2;
            }
            return JdbcProxy.call(statement, method, args);
        });
    }

    // The Generic editor can bind even numeric measurements as strings. The upstream
    // driver substitutes setString literally, so convert the value before binding it.
    private void bindString(PreparedStatement statement, String value) throws SQLException {
        try {
            switch (type) {
                case "INT32":
                    statement.setInt(2, Integer.parseInt(value.trim()));
                    return;
                case "INT64":
                    statement.setLong(2, Long.parseLong(value.trim()));
                    return;
                case "FLOAT":
                    float f = Float.parseFloat(value);
                    if (Float.isFinite(f)) {
                        statement.setFloat(2, f);
                        return;
                    }
                    break;
                case "DOUBLE":
                    double d = Double.parseDouble(value);
                    if (Double.isFinite(d)) {
                        statement.setDouble(2, d);
                        return;
                    }
                    break;
                case "BOOLEAN":
                    if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) {
                        statement.setBoolean(2, Boolean.parseBoolean(value));
                        return;
                    }
                    break;
                case "TEXT":
                    if (!value.contains("'") && !value.contains("\\")) {
                        statement.setString(2, "'" + value + "'");
                        return;
                    }
                    break;
                default:
                    break;
            }
        } catch (NumberFormatException invalid) {
            throw new SQLException("Invalid " + type + " measurement.", "22018", invalid);
        }
        throw new SQLException("Use native IoTDB SQL for this " + type + " value.");
    }
}
