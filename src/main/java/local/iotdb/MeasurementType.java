package local.iotdb;

import java.math.BigDecimal;
import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;

/** Keep the JDBC column type and the setter used for grid writes in sync. */
enum MeasurementType {
    BOOLEAN(JDBCType.BOOLEAN),
    INT32(JDBCType.INTEGER),
    INT64(JDBCType.BIGINT),
    FLOAT(JDBCType.FLOAT),
    DOUBLE(JDBCType.DOUBLE),
    TEXT(JDBCType.VARCHAR),
    UNKNOWN(JDBCType.VARCHAR);

    final JDBCType jdbc;

    MeasurementType(JDBCType jdbc) {
        this.jdbc = jdbc;
    }

    static MeasurementType from(String name) {
        if (name == null) {
            return UNKNOWN;
        }
        try {
            return valueOf(name);
        } catch (IllegalArgumentException unsupported) {
            // Preserve browsing when a server reports a type this adapter cannot write.
            return UNKNOWN;
        }
    }

    // The Generic editor may send a String or a BigDecimal for the same measurement.
    // IoTDB JDBC 0.13 does not implement setBigDecimal.
    void bind(PreparedStatement statement, int index, Object value) throws SQLException {
        switch (this) {
            case TEXT:
                // IoTDB JDBC substitutes setString literally.
                if (!(value instanceof String) || ((String) value).contains("'") || ((String) value).contains("\\")) {
                    throw new SQLException("Use native IoTDB SQL for this TEXT value.");
                }
                statement.setString(index, "'" + value + "'");
                return;
            case BOOLEAN:
                String flag = value.toString();
                if (!"true".equalsIgnoreCase(flag) && !"false".equalsIgnoreCase(flag)) {
                    throw new SQLException("Expected true or false for a BOOLEAN measurement.", "22018");
                }
                statement.setBoolean(index, Boolean.parseBoolean(flag));
                return;
            case UNKNOWN:
                throw new SQLFeatureNotSupportedException("Unsupported measurement type for grid edits.");
            default:
                bindNumber(statement, index, value);
        }
    }

    private void bindNumber(PreparedStatement statement, int index, Object value) throws SQLException {
        if (!(value instanceof Number || value instanceof String)) {
            throw new SQLException("Expected a numeric " + this + " measurement.", "22018");
        }
        try {
            Number number = value instanceof Number ? (Number) value : new BigDecimal(value.toString().trim());
            switch (this) {
                case INT32:
                    statement.setInt(index, decimal(number).intValueExact());
                    return;
                case INT64:
                    statement.setLong(index, decimal(number).longValueExact());
                    return;
                case FLOAT:
                    float f = number.floatValue();
                    checkRange(number, f);
                    statement.setFloat(index, f);
                    return;
                case DOUBLE:
                    double d = number.doubleValue();
                    checkRange(number, d);
                    statement.setDouble(index, d);
                    return;
                default:
                    throw new SQLFeatureNotSupportedException("Not a numeric measurement: " + this);
            }
        } catch (NumberFormatException invalid) {
            throw new SQLException("Invalid " + this + " measurement.", "22018", invalid);
        } catch (ArithmeticException invalid) {
            throw new SQLException("Expected a whole number within the " + this + " range.", "22003", invalid);
        }
    }

    private void checkRange(Number original, double converted) throws SQLException {
        if (!Double.isFinite(converted) || (converted == 0 && decimal(original).signum() != 0)) {
            throw new SQLException("Measurement outside the " + this + " range.", "22003");
        }
    }

    private static BigDecimal decimal(Number value) {
        return value instanceof BigDecimal ? (BigDecimal) value : new BigDecimal(value.toString());
    }
}
