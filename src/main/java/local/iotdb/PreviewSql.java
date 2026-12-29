package local.iotdb;

import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Translate DBeaver's virtual tables only when a single known timeseries matches. */
final class PreviewSql {
    private static final Pattern READ = Pattern.compile("(?is)^\\s*(SELECT|SHOW|COUNT|LIST|EXPLAIN)\\b[^;]*;?\\s*$");
    private static final Pattern INTO = Pattern.compile("(?i)\\bINTO\\b");
    private static final Pattern SIMPLE_PATH = Pattern.compile("root(?:[.][a-zA-Z0-9_]+){2,}");
    private static final Pattern PREVIEW = Pattern.compile(
            "(?is)^\\s*SELECT\\s+(\\*|COUNT\\s*\\(\\s*\\*\\s*\\))\\s+FROM\\s+([^\\s;]+)(?=\\s|;|$)(.*)$");
    // Skip quoted filters and match only an explicit sort on the grid's time column.
    private static final Pattern TIME_ORDER = Pattern.compile(
            "(?is)'(?:''|\\\\.|[^'\\\\])*+'|\"(?:\"\"|\\\\.|[^\"\\\\])*+\"|`[^`]*`"
                    + "|\\bORDER\\s+BY\\s+(`Time`|\"Time\"|1\\b)");

    private PreviewSql() {
    }

    @FunctionalInterface
    interface SeriesSource {
        List<Series> load() throws SQLException;
    }

    static String translate(String input, SeriesSource source) throws SQLException {
        if (input == null || !READ.matcher(input).matches() || INTO.matcher(input).find()) {
            throw new SQLFeatureNotSupportedException("This profile only supports read queries.");
        }

        Matcher query = PREVIEW.matcher(input);
        if (!query.matches()) {
            return input;
        }
        String name = query.group(2).replace("`", "").replace("\"", "");
        if (name.indexOf('.') < 0) {
            return input;
        }

        Series series = resolve(name, source.load());
        if (series == null) {
            return input;
        }
        if (!SIMPLE_PATH.matcher(series.path).matches()) {
            throw new SQLException("Use native IoTDB SQL for quoted path nodes.");
        }

        String sensor = "`" + series.sensor + "`";
        boolean data = query.group(1).equals("*");
        String projection = data ? sensor + " AS " + sensor : "COUNT(" + sensor + ")";
        String tail = data ? previewOrder(query.group(3)) : query.group(3);
        return "SELECT " + projection + " FROM " + series.device + tail;
    }

    private static Series resolve(String name, List<Series> series) throws SQLException {
        Series chosen = null;
        for (Series candidate : series) {
            if (candidate.matchesName(name)) {
                if (chosen != null) {
                    throw new SQLException("Ambiguous series. Use the fully qualified name.");
                }
                chosen = candidate;
            }
        }
        return chosen;
    }

    // Normalize an explicit column reference, leaving IoTDB's default order untouched.
    private static String previewOrder(String tail) {
        Matcher token = TIME_ORDER.matcher(tail);
        while (token.find()) {
            if (token.group(1) != null) {
                return tail.substring(0, token.start(1)) + "TIME" + tail.substring(token.end(1));
            }
        }
        return tail;
    }
}
