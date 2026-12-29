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

/** Expose storage groups as JDBC catalogs and their complete relative paths as tables. */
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

    synchronized void invalidate() {
        snapshot = null;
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
            case "isReadOnly":
                return handle.isReadOnly() || (delegate != null && delegate.isReadOnly());
            case "getIdentifierQuoteString":
                return "`";
            case "getCatalogTerm":
                return "Storage group";
            case "getSchemaTerm":
                return "";
            case "getSearchStringEscape":
                return "\\";
            case "getCatalogSeparator":
                return ".";
            case "supportsCatalogsInDataManipulation":
            case "supportsCatalogsInTableDefinitions":
            case "supportsMixedCaseIdentifiers":
            case "supportsMixedCaseQuotedIdentifiers":
            case "isCatalogAtStart":
                return true;
            // IoTDB supports Statement batches, but not PreparedStatement.addBatch() for grid edits.
            case "supportsBatchUpdates":
            case "supportsSchemasInDataManipulation":
            case "supportsSchemasInTableDefinitions":
            case "supportsSchemasInIndexDefinitions":
            case "supportsSchemasInPrivilegeDefinitions":
            case "supportsSchemasInProcedureCalls":
            case "storesUpperCaseIdentifiers":
            case "storesUpperCaseQuotedIdentifiers":
            case "storesLowerCaseIdentifiers":
            case "storesLowerCaseQuotedIdentifiers":
                return false;
            case "getCatalogs":
                return catalogs();
            case "getSchemas":
                return MetadataRows.empty("TABLE_SCHEM TABLE_CATALOG");
            case "getTableTypes":
                return MetadataRows.result("TABLE_TYPE", Collections.singletonList(new Object[]{"TABLE"}));
            case "getTables":
                return tables(args);
            case "getColumns":
                return columns(args);
            case "getPrimaryKeys":
                return primaryKeys(args);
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

    private ResultSet tables(Object[] args) throws SQLException {
        String[] types = (String[]) args[3];
        if (types != null && !Arrays.asList(types).contains("TABLE")) {
            return MetadataRows.empty(MetadataRows.TABLES);
        }
        List<Object[]> rows = new ArrayList<>();
        for (Series series : refresh()) {
            if (matchesTable(args, series)) {
                rows.add(new Object[]{series.catalog, null, series.relativePath, "TABLE",
                        series.path + "  [" + series.typeName + "]"});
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
                rows.add(new Object[]{series.catalog, null, series.relativePath, "Time",
                        Types.TIMESTAMP, "TIMESTAMP", 23, null, 3, 10, DatabaseMetaData.columnNoNulls,
                        "Time", null, null, null, null, 1, "NO", null, null, null, null, "NO", "NO"});
            }
            if (matches(column, series.sensor)) {
                rows.add(new Object[]{series.catalog, null, series.relativePath, series.sensor,
                        series.type.jdbc.getVendorTypeNumber(), series.typeName, null, null, null, 10,
                        DatabaseMetaData.columnNullable, series.path, null, null, null, null, 2, "YES",
                        null, null, null, null, "NO", "NO"});
            }
        }
        return MetadataRows.result(MetadataRows.COLUMNS, rows);
    }

    // Each virtual table represents a single measurement with one value per timestamp.
    private ResultSet primaryKeys(Object[] args) throws SQLException {
        List<Object[]> rows = new ArrayList<>();
        for (Series series : currentSeries()) {
            if ((args[2] == null || series.relativePath.equals(args[2])) && matchesTable(args, series)) {
                rows.add(new Object[]{series.catalog, null, series.relativePath, "Time", (short) 1, "PK_TIME"});
            }
        }
        return MetadataRows.result(MetadataRows.PRIMARY_KEYS, rows);
    }

    private static boolean matchesTable(Object[] args, Series series) {
        String catalog = (String) args[0];
        return (catalog == null || catalog.equals(series.catalog))
                && matches((String) args[1], "")
                && matches((String) args[2], series.relativePath);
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
