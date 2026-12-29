package local.iotdb;

import static local.iotdb.Series.NODE;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Map DBeaver's parameterized single-series edits to native IoTDB writes. */
final class GridWrite {
    private static final String PATH = NODE + "(?:[.]" + NODE + ")*";
    private static final Pattern TARGET = Pattern.compile(
            "(?is)^\\s*(?:(?<insert>INSERT\\s+INTO)|(?<update>UPDATE)|DELETE\\s+FROM)"
                    + "\\s+`(?<catalog>root[.]" + PATH + ")`[.](?<table>`" + PATH + "`|" + NODE + ")"
                    + "\\s*(?<clause>.*?)\\s*;?\\s*$");
    private static final String COLUMN = "(`" + NODE + "`|" + NODE + ")";
    private static final String TIME_KEY = "(?i:WHERE\\s+(?:`Time`|Time)\\s*=\\s*\\?)";
    private static final Pattern INSERT = Pattern.compile("\\(\\s*" + COLUMN + "\\s*,\\s*" + COLUMN
            + "\\s*\\)\\s*(?i:VALUES)\\s*\\(\\s*\\?\\s*,\\s*\\?\\s*\\)");
    private static final Pattern UPDATE = Pattern.compile("(?i:SET)\\s+" + COLUMN + "\\s*=\\s*\\?\\s+" + TIME_KEY);

    final String sql;
    private final int timeIndex;
    private final MeasurementType type;

    private GridWrite(String sql, int timeIndex, MeasurementType type) {
        this.sql = sql;
        this.timeIndex = timeIndex;
        this.type = type;
    }

    static GridWrite parse(String sql, TreeMetadata metadata) throws SQLException {
        Matcher target = TARGET.matcher(sql);
        if (!target.matches()) {
            return null;
        }
        String catalog = target.group("catalog");
        String table = unquote(target.group("table"));
        for (Series series : metadata.currentSeries()) {
            if (series.catalog.equals(catalog) && series.relativePath.equals(table)) {
                return plan(target, series, metadata.serverVersion());
            }
        }
        throw new SQLException("Unknown series. Refresh the storage group before editing.");
    }

    private static GridWrite plan(Matcher target, Series series, ServerVersion version) throws SQLException {
        String clause = target.group("clause");
        String sensor = series.sqlSensor(version);
        String insert = "INSERT INTO " + series.device + "(time," + sensor + ") VALUES (?,?)";
        if (target.group("insert") != null) {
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
        } else if (target.group("update") != null) {
            Matcher update = UPDATE.matcher(clause);
            if (update.matches() && series.sensor.equals(unquote(update.group(1)))) {
                return new GridWrite(insert, 2, series.type);
            }
        } else if (clause.matches(TIME_KEY)) {
            return new GridWrite("DELETE FROM " + series.device + "." + sensor + " WHERE time = ?", 1, null);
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
                } else {
                    type.bind(statement, 2, args[1]);
                }
                return null;
            }
            return JdbcProxy.call(statement, method, args);
        });
    }
}
