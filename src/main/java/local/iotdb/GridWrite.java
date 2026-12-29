package local.iotdb;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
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
                    statement.setLong(1, GridTime.toMillis(args[1]));
                    return null;
                }
                bindMeasurement(statement, args[1]);
                return null;
            }
            return JdbcProxy.call(statement, method, args);
        });
    }

    // DBeaver sends decimals via setBigDecimal, which IoTDB JDBC 0.13 does not implement.
    // Bind by the measurement type even when the editor uses setString or setObject.
    private void bindMeasurement(PreparedStatement statement, Object value) throws SQLException {
        if ("TEXT".equals(type)) {
            // The upstream driver substitutes setString literally.
            if (!(value instanceof String) || ((String) value).contains("'") || ((String) value).contains("\\")) {
                throw new SQLException("Use native IoTDB SQL for this TEXT value.");
            }
            statement.setString(2, "'" + value + "'");
            return;
        }
        if ("BOOLEAN".equals(type)) {
            String flag = value.toString();
            if (!"true".equalsIgnoreCase(flag) && !"false".equalsIgnoreCase(flag)) {
                throw new SQLException("Expected true or false for a BOOLEAN measurement.", "22018");
            }
            statement.setBoolean(2, Boolean.parseBoolean(flag));
            return;
        }
        if (!(value instanceof Number || value instanceof String)) {
            throw new SQLException("Expected a numeric " + type + " measurement.", "22018");
        }
        bindNumber(statement, value);
    }

    private void bindNumber(PreparedStatement statement, Object value) throws SQLException {
        try {
            Number number = value instanceof Number ? (Number) value : new BigDecimal(value.toString().trim());
            switch (type) {
                case "INT32":
                    statement.setInt(2, decimal(number).intValueExact());
                    return;
                case "INT64":
                    statement.setLong(2, decimal(number).longValueExact());
                    return;
                case "FLOAT":
                    float f = number.floatValue();
                    if (Float.isFinite(f) && (f != 0 || decimal(number).signum() == 0)) {
                        statement.setFloat(2, f);
                        return;
                    }
                    break;
                case "DOUBLE":
                    double d = number.doubleValue();
                    if (Double.isFinite(d) && (d != 0 || decimal(number).signum() == 0)) {
                        statement.setDouble(2, d);
                        return;
                    }
                    break;
                default:
                    throw new SQLFeatureNotSupportedException("Unsupported measurement type " + type);
            }
        } catch (NumberFormatException invalid) {
            throw new SQLException("Invalid " + type + " measurement.", "22018", invalid);
        } catch (ArithmeticException invalid) {
            throw new SQLException("Expected a whole number within the " + type + " range.", "22003", invalid);
        }
        throw new SQLException("Measurement outside the " + type + " range.", "22003");
    }

    private static BigDecimal decimal(Number value) {
        return value instanceof BigDecimal ? (BigDecimal) value : new BigDecimal(value.toString());
    }
}
