package local.iotdb;

import java.lang.reflect.InvocationHandler;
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
                return JdbcProxy.wrap(Statement.class, new StatementHandler(statement, null));
            case "prepareStatement":
                return prepare(method, args);
            default:
                return JdbcProxy.call(raw, method, args);
        }
    }

    private PreparedStatement prepare(Method method, Object[] args) throws Throwable {
        PreviewSql.Query query = preview.plan((String) args[0]);
        GridWrite grid = null;
        if (!query.readQuery) {
            requireWritable();
            grid = GridWrite.parse(query.sql, metadata);
        }
        PreparedStatement statement;
        if (grid == null) {
            args[0] = query.sql;
            statement = (PreparedStatement) JdbcProxy.call(raw, method, args);
        } else {
            // Grid edits never return generated keys. IoTDB does not implement that overload.
            statement = grid.bind(raw.prepareStatement(grid.sql));
        }
        return JdbcProxy.wrap(PreparedStatement.class, new StatementHandler(statement, query));
    }

    private void requireWritable() throws SQLException {
        if (readOnly) {
            throw new SQLException("This connection is read-only.", "25006");
        }
    }

    // Each statement tracks its own preview between execute() and getResultSet().
    private final class StatementHandler implements InvocationHandler {
        private final Statement statement;
        private final PreviewSql.Query prepared;
        private Series resultSeries;

        StatementHandler(Statement statement, PreviewSql.Query prepared) {
            this.statement = statement;
            this.prepared = prepared;
        }

        @Override
        public Object invoke(Object self, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (name.equals("getConnection")) {
                return handle;
            }
            if (name.equals("addBatch")) {
                requireWritable();
                if (args != null && args.length > 0) {
                    args[0] = preview.plan((String) args[0]).sql;
                }
            }
            Object result = name.startsWith("execute")
                    ? execute(method, args)
                    : JdbcProxy.call(statement, method, args);
            if (result instanceof ResultSet && (name.equals("executeQuery") || name.equals("getResultSet"))) {
                return TimestampView.wrap((ResultSet) result, resultSeries, readOnly);
            }
            return result;
        }

        private Object execute(Method method, Object[] args) throws Throwable {
            PreviewSql.Query query = prepared;
            if (args != null && args.length > 0) {
                query = preview.plan((String) args[0]);
                args[0] = query.sql;
            }
            resultSeries = query == null ? null : query.series;
            String name = method.getName();
            boolean write = name.endsWith("Batch") || name.endsWith("Update") || query == null || !query.readQuery;
            if (!write) {
                return JdbcProxy.call(statement, method, args);
            }
            // The connection may have switched to read-only after prepareStatement or addBatch.
            requireWritable();
            try {
                return JdbcProxy.call(statement, method, args);
            } finally {
                // A batch can partially succeed before the driver reports an error.
                metadata.invalidate();
            }
        }
    }
}
