package local.iotdb;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Expose storage groups, path folders and timeseries as JDBC catalogs, schemas and tables. */
final class TreeMetadata {
    private static final long CACHE_NANOS = TimeUnit.SECONDS.toNanos(5);

    private final Connection raw;
    private final Connection handle;
    private ServerVersion version;
    private List<Series> snapshot;
    private long readAt;

    TreeMetadata(Connection raw, Connection handle) {
        this.raw = raw;
        this.handle = handle;
    }

    DatabaseMetaData view() throws SQLException {
        DatabaseMetaData delegate = raw.getMetaData();
        return JdbcProxy.wrap(DatabaseMetaData.class, (self, method, args) -> lookup(delegate, method, args));
    }

    synchronized ServerVersion serverVersion() {
        if (version == null || version == ServerVersion.UNKNOWN) {
            version = ServerVersion.read(raw);
        }
        return version;
    }

    // Column lookups and previews can reuse the snapshot taken while expanding the tree.
    synchronized List<Series> currentSeries() throws SQLException {
        if (snapshot == null || System.nanoTime() - readAt >= CACHE_NANOS) {
            return refresh();
        }
        return snapshot;
    }

    private synchronized List<Series> refresh() throws SQLException {
        List<Series> entries = new ArrayList<>();
        try (Statement statement = raw.createStatement();
             ResultSet rows = statement.executeQuery("SHOW TIMESERIES")) {
            while (rows.next()) {
                entries.add(new Series(rows.getString(1), rows.getString(3), rows.getString(4)));
            }
        }
        entries.sort(Comparator.comparing(series -> series.path));
        snapshot = entries;
        readAt = System.nanoTime();
        return snapshot;
    }

    private Object lookup(DatabaseMetaData delegate, Method method, Object[] args) throws Throwable {
        switch (method.getName()) {
            case "getConnection":
                return handle;
            case "getDatabaseProductVersion":
                return serverVersion().product;
            case "getDatabaseMajorVersion":
                return serverVersion().major;
            case "getDatabaseMinorVersion":
                return serverVersion().minor;
            case "getIdentifierQuoteString":
                return "`";
            case "getCatalogTerm":
                return "Storage group";
            case "getSchemaTerm":
                return "Path";
            case "getSearchStringEscape":
                return "\\";
            case "getCatalogSeparator":
                return ".";
            case "supportsSchemasInDataManipulation":
            case "supportsCatalogsInDataManipulation":
            case "supportsSchemasInTableDefinitions":
            case "supportsCatalogsInTableDefinitions":
            case "supportsMixedCaseIdentifiers":
            case "supportsMixedCaseQuotedIdentifiers":
            case "isReadOnly":
            case "isCatalogAtStart":
                return true;
            case "storesUpperCaseIdentifiers":
            case "storesUpperCaseQuotedIdentifiers":
            case "storesLowerCaseIdentifiers":
            case "storesLowerCaseQuotedIdentifiers":
                return false;
            case "getCatalogs":
                return catalogs();
            case "getSchemas":
                return schemas(args);
            case "getTableTypes":
                return MetadataRows.result("TABLE_TYPE", Collections.singletonList(new Object[]{"TABLE"}));
            case "getTables":
                return tables(args);
            case "getColumns":
                return columns(args);
            case "getPrimaryKeys":
                return MetadataRows.empty(MetadataRows.PRIMARY_KEYS);
            case "getImportedKeys":
            case "getExportedKeys":
            case "getCrossReference":
                return MetadataRows.empty(MetadataRows.FOREIGN_KEYS);
            case "getIndexInfo":
                return MetadataRows.empty(MetadataRows.INDEXES);
            case "getProcedures":
                return MetadataRows.empty(MetadataRows.PROCEDURES);
            case "getFunctions":
                return MetadataRows.empty(MetadataRows.FUNCTIONS);
            default:
                return JdbcProxy.call(delegate, method, args);
        }
    }

    private ResultSet catalogs() throws SQLException {
        List<Object[]> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Series series : refresh()) {
            if (seen.add(series.catalog)) {
                rows.add(new Object[]{series.catalog});
            }
        }
        return MetadataRows.result("TABLE_CAT", rows);
    }

    private ResultSet schemas(Object[] args) throws SQLException {
        List<Object[]> rows = new ArrayList<>();
        Set<List<String>> seen = new HashSet<>();
        for (Series series : refresh()) {
            if (matchesFolder(args, series) && seen.add(Arrays.asList(series.catalog, series.folder))) {
                rows.add(new Object[]{series.folder, series.catalog});
            }
        }
        return MetadataRows.result("TABLE_SCHEM TABLE_CATALOG", rows);
    }

    private ResultSet tables(Object[] args) throws SQLException {
        String[] types = (String[]) args[3];
        if (types != null && !Arrays.asList(types).contains("TABLE")) {
            return MetadataRows.empty(MetadataRows.TABLES);
        }
        List<Object[]> rows = new ArrayList<>();
        for (Series series : refresh()) {
            if (matchesTable(args, series)) {
                rows.add(new Object[]{series.catalog, series.folder, series.leaf, "TABLE",
                        series.path + "  [" + series.type + "]"});
            }
        }
        return MetadataRows.result(MetadataRows.TABLES, rows);
    }

    private ResultSet columns(Object[] args) throws SQLException {
        List<Object[]> rows = new ArrayList<>();
        for (Series series : currentSeries()) {
            if (!matchesTable(args, series)) {
                continue;
            }
            String column = (String) args[3];
            if (matches(column, "Time")) {
                rows.add(new Object[]{series.catalog, series.folder, series.leaf, "Time",
                        Types.TIMESTAMP, "TIMESTAMP", 23, null, 3, 10, DatabaseMetaData.columnNoNulls,
                        "Time", null, null, null, null, 1, "NO", null, null, null, null, "NO", "NO"});
            }
            if (matches(column, series.sensor)) {
                rows.add(new Object[]{series.catalog, series.folder, series.leaf, series.sensor,
                        series.jdbcType(), series.type, null, null, null, 10, DatabaseMetaData.columnNullable,
                        series.path, null, null, null, null, 2, "YES", null, null, null, null, "NO", "NO"});
            }
        }
        return MetadataRows.result(MetadataRows.COLUMNS, rows);
    }

    private static boolean matchesFolder(Object[] args, Series series) {
        return args == null || (matches((String) args[0], series.catalog) && matches((String) args[1], series.folder));
    }

    private static boolean matchesTable(Object[] args, Series series) {
        return matchesFolder(args, series) && matches((String) args[2], series.leaf);
    }

    // JDBC uses % and _, while DBeaver may also send * or **.
    private static boolean matches(String expression, String value) {
        if (expression == null || expression.isEmpty() || expression.equals("%") || expression.equals("*")
                || expression.equals("**") || expression.equals(value)) {
            return true;
        }
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '%' || c == '*') {
                regex.append(".*");
            } else if (c == '_') {
                regex.append('.');
            } else {
                if (c == '\\' && i + 1 < expression.length()) {
                    c = expression.charAt(++i);
                }
                regex.append(Pattern.quote(Character.toString(c)));
            }
        }
        return value.matches(regex.toString());
    }
}
