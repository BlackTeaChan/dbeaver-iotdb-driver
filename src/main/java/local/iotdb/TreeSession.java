package local.iotdb;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;

/** One browsing session per JDBC connection, including its own metadata snapshot. */
final class TreeSession {
    private final Connection raw;
    private final Connection handle;
    private final TreeMetadata metadata;
    private final PreviewSql preview;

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
                return true;
            case "prepareCall":
                throw new SQLFeatureNotSupportedException("Stored procedures are disabled.");
            case "createStatement":
                Statement statement = (Statement) JdbcProxy.call(raw, method, args);
                return wrapStatement(Statement.class, statement);
            case "prepareStatement":
                args[0] = preview.translate((String) args[0]);
                PreparedStatement prepared = (PreparedStatement) JdbcProxy.call(raw, method, args);
                return wrapStatement(PreparedStatement.class, prepared);
            default:
                return JdbcProxy.call(raw, method, args);
        }
    }

    private <T extends Statement> T wrapStatement(Class<T> type, T statement) {
        return JdbcProxy.wrap(type, (self, method, args) -> {
            String name = method.getName();
            if (name.equals("getConnection")) {
                return handle;
            }
            if (name.contains("Batch") || name.startsWith("executeUpdate") || name.startsWith("executeLargeUpdate")) {
                throw new SQLFeatureNotSupportedException("Updates are disabled in this profile.");
            }
            if ((name.equals("execute") || name.equals("executeQuery")) && args != null && args.length > 0) {
                args[0] = preview.translate((String) args[0]);
            }
            Object result = JdbcProxy.call(statement, method, args);
            if (result instanceof ResultSet && (name.equals("executeQuery") || name.equals("getResultSet"))) {
                return TimestampView.wrap((ResultSet) result);
            }
            return result;
        });
    }
}
