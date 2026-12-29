package local.iotdb;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;

/** One session per JDBC connection, including its own metadata snapshot and read-only flag. */
final class TreeSession {
    private final Connection raw;
    private final Connection handle;
    private final TreeMetadata metadata;
    private final PreviewSql preview;
    private volatile boolean readOnly;

    static Connection open(Connection raw) {
        return new TreeSession(raw).handle;
    }

    private TreeSession(Connection raw) {
        this.raw = raw;
        this.handle = JdbcProxy.wrap(Connection.class, this::connection);
        this.metadata = new TreeMetadata(raw, handle);
        this.preview = new PreviewSql(metadata::currentSeries, metadata::serverVersion);
    }

    private Object connection(Object self, Method method, Object[] args) throws Throwable {
        switch (method.getName()) {
            case "getMetaData":
                return metadata.view();
            case "getSchema":
            case "getCatalog":
                return null;
            case "isReadOnly":
                return readOnly;
            case "setReadOnly":
                // IoTDB JDBC 0.13.4 rejects setReadOnly(true). Enforce the flag at execution as well.
                readOnly = (boolean) args[0];
                return null;
            case "prepareCall":
                throw new SQLFeatureNotSupportedException("Stored procedures are disabled.");
            case "createStatement":
                Statement statement = (Statement) JdbcProxy.call(raw, method, args);
                return wrapStatement(Statement.class, statement, null);
            case "prepareStatement":
                PreviewSql.Query query = plan((String) args[0]);
                GridWrite grid = GridWrite.parse(query.sql, metadata);
                args[0] = query.sql;
                // Grid edits never return generated keys. IoTDB does not implement that overload.
                PreparedStatement prepared = grid == null ? (PreparedStatement) JdbcProxy.call(raw, method, args)
                        : grid.bind(raw.prepareStatement(grid.sql));
                return wrapStatement(PreparedStatement.class, prepared, query);
            default:
                return JdbcProxy.call(raw, method, args);
        }
    }

    private void requireWritable() throws SQLException {
        if (readOnly) {
            throw new SQLException("This connection is read-only.", "25006");
        }
    }

    private PreviewSql.Query plan(String sql) throws SQLException {
        if (!PreviewSql.isReadQuery(sql)) {
            requireWritable();
        }
        return preview.plan(sql);
    }

    private <T extends Statement> T wrapStatement(Class<T> type, T statement, PreviewSql.Query prepared) {
        class Execution {
            Series series;
        }
        Execution current = new Execution();
        return JdbcProxy.wrap(type, (self, method, args) -> {
            String name = method.getName();
            if (name.equals("getConnection")) {
                return handle;
            }
            if (name.equals("addBatch")) {
                requireWritable();
                if (args != null && args.length > 0) {
                    args[0] = plan((String) args[0]).sql;
                }
            }
            boolean write = false;
            if (name.startsWith("execute")) {
                PreviewSql.Query query = prepared;
                if (args != null && args.length > 0) {
                    query = plan((String) args[0]);
                    args[0] = query.sql;
                }
                current.series = query == null ? null : query.series;
                write = name.endsWith("Batch") || name.endsWith("Update")
                        || query == null || !PreviewSql.isReadQuery(query.sql);
                if (write) {
                    requireWritable();
                }
            }
            Object result;
            try {
                result = JdbcProxy.call(statement, method, args);
            } finally {
                // A batch can partially succeed before the driver reports an error.
                if (write) {
                    metadata.invalidate();
                }
            }
            if (result instanceof ResultSet && (name.equals("executeQuery") || name.equals("getResultSet"))) {
                return TimestampView.wrap((ResultSet) result, current.series, readOnly);
            }
            return result;
        });
    }
}
