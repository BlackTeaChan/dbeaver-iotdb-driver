package local.iotdb;

import java.sql.SQLException;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Translate DBeaver's virtual tables only when a single known timeseries matches. */
final class PreviewSql {
    private static final Pattern READ = Pattern.compile("(?is)^\\s*(SELECT|SHOW|COUNT|LIST|EXPLAIN)\\b[^;]*;?\\s*$");
    private static final Pattern INTO = Pattern.compile("(?i)\\bINTO\\b");
    private static final Pattern SIMPLE_PATH = Pattern.compile("root(?:[.][a-zA-Z0-9_\\p{IsHan}]+){2,}");
    private static final Pattern PREVIEW = Pattern.compile(
            "(?is)^\\s*SELECT\\s+(\\*|COUNT\\s*\\(\\s*\\*\\s*\\))\\s+FROM\\s+([^\\s;]+)(?=\\s|;|$)(.*)$");
    // Skip string literals so filter text is never mistaken for a column or sort instruction.
    private static final Pattern TAIL_TOKEN = Pattern.compile(
            "(?is)'(?:''|\\\\.|[^'\\\\])*+'|\"(?:\"\"|\\\\.|[^\"\\\\])*+\"|`([^`]*)`"
                    + "|\\bORDER\\s+BY\\s+(`Time`|\"Time\"|1\\b)");

    private final SeriesSource source;
    private final Supplier<ServerVersion> serverVersion;

    PreviewSql(SeriesSource source, Supplier<ServerVersion> serverVersion) {
        this.source = source;
        this.serverVersion = serverVersion;
    }

    @FunctionalInterface
    interface SeriesSource {
        List<Series> load() throws SQLException;
    }

    static boolean isReadQuery(String sql) {
        return sql != null && READ.matcher(sql).matches() && !INTO.matcher(sql).find();
    }

    static final class Query {
        final String sql;
        final Series series;

        Query(String sql, Series series) {
            this.sql = sql;
            this.series = series;
        }
    }

    String translate(String input) throws SQLException {
        return plan(input).sql;
    }

    Query plan(String input) throws SQLException {
        if (input == null || input.trim().isEmpty()) {
            throw new SQLException("SQL cannot be empty.");
        }
        Matcher query = PREVIEW.matcher(input);
        if (!query.matches() || !isReadQuery(input)) {
            return new Query(input, null);
        }
        String name = query.group(2).replace("`", "").replace("\"", "");
        if (name.indexOf('.') < 0) {
            return new Query(input, null);
        }

        Series series = resolve(name, source.load());
        if (series == null) {
            return new Query(input, null);
        }
        if (!SIMPLE_PATH.matcher(series.path).matches()) {
            throw new SQLException("Use native IoTDB SQL for quoted path nodes.");
        }

        boolean backticks = serverVersion.get().supportsBackticks();
        String sensor = backticks ? "`" + series.sensor + "`" : series.sensor;
        boolean data = query.group(1).equals("*");
        String projection = data ? sensor + " AS " + sensor : "COUNT(" + sensor + ")";
        String tail = previewTail(query.group(3), series.sensor, backticks, data);
        return new Query("SELECT " + projection + " FROM " + series.device + tail, data ? series : null);
    }

    private static Series resolve(String name, List<Series> series) throws SQLException {
        boolean qualified = name.startsWith("root.");
        Series chosen = null;
        for (Series candidate : series) {
            if (name.equals(qualified ? candidate.path : candidate.relativePath)) {
                if (chosen != null) {
                    throw new SQLException("Ambiguous series. Use the fully qualified name.");
                }
                chosen = candidate;
            }
        }
        return chosen;
    }

    // IoTDB 0.12 rejects backticks. Only unwrap columns known to belong to this preview.
    private static String previewTail(String tail, String sensor, boolean backticks, boolean data) {
        Matcher token = TAIL_TOKEN.matcher(tail);
        StringBuilder result = new StringBuilder();
        int offset = 0;
        while (token.find()) {
            String column = token.group(1);
            if (data && token.group(2) != null) {
                result.append(tail, offset, token.start(2)).append("TIME");
                offset = token.end(2);
            } else if (!backticks && (sensor.equals(column) || "Time".equalsIgnoreCase(column))) {
                result.append(tail, offset, token.start()).append(column);
                offset = token.end();
            }
        }
        return offset == 0 ? tail : result.append(tail, offset, tail.length()).toString();
    }
}
