package local.iotdb;

import java.sql.JDBCType;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import javax.sql.rowset.CachedRowSet;
import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;

/** Build disconnected metadata results. Unannotated fields are JDBC VARCHAR columns. */
final class MetadataRows {
    static final String TABLES = "TABLE_CAT TABLE_SCHEM TABLE_NAME TABLE_TYPE REMARKS "
            + "TYPE_CAT TYPE_SCHEM TYPE_NAME SELF_REFERENCING_COL_NAME REF_GENERATION";
    static final String COLUMNS = "TABLE_CAT TABLE_SCHEM TABLE_NAME COLUMN_NAME DATA_TYPE:INTEGER TYPE_NAME "
            + "COLUMN_SIZE:INTEGER BUFFER_LENGTH:INTEGER DECIMAL_DIGITS:INTEGER NUM_PREC_RADIX:INTEGER "
            + "NULLABLE:INTEGER REMARKS COLUMN_DEF SQL_DATA_TYPE:INTEGER SQL_DATETIME_SUB:INTEGER "
            + "CHAR_OCTET_LENGTH:INTEGER ORDINAL_POSITION:INTEGER IS_NULLABLE SCOPE_CATALOG SCOPE_SCHEMA "
            + "SCOPE_TABLE SOURCE_DATA_TYPE:SMALLINT IS_AUTOINCREMENT IS_GENERATEDCOLUMN";
    static final String PRIMARY_KEYS = "TABLE_CAT TABLE_SCHEM TABLE_NAME COLUMN_NAME KEY_SEQ:SMALLINT PK_NAME";
    static final String FOREIGN_KEYS = "PKTABLE_CAT PKTABLE_SCHEM PKTABLE_NAME PKCOLUMN_NAME FKTABLE_CAT "
            + "FKTABLE_SCHEM FKTABLE_NAME FKCOLUMN_NAME KEY_SEQ:SMALLINT UPDATE_RULE:SMALLINT "
            + "DELETE_RULE:SMALLINT FK_NAME PK_NAME DEFERRABILITY:SMALLINT";
    static final String INDEXES = "TABLE_CAT TABLE_SCHEM TABLE_NAME NON_UNIQUE:BOOLEAN INDEX_QUALIFIER "
            + "INDEX_NAME TYPE:SMALLINT ORDINAL_POSITION:SMALLINT COLUMN_NAME ASC_OR_DESC CARDINALITY:BIGINT "
            + "PAGES:BIGINT FILTER_CONDITION";
    static final String PROCEDURES = "PROCEDURE_CAT PROCEDURE_SCHEM PROCEDURE_NAME R1 R2 R3 REMARKS "
            + "PROCEDURE_TYPE:SMALLINT SPECIFIC_NAME";
    static final String FUNCTIONS = "FUNCTION_CAT FUNCTION_SCHEM FUNCTION_NAME REMARKS FUNCTION_TYPE:SMALLINT "
            + "SPECIFIC_NAME";

    private MetadataRows() {
    }

    static ResultSet empty(String spec) throws SQLException {
        return result(spec, Collections.emptyList());
    }

    static ResultSet result(String spec, List<Object[]> rows) throws SQLException {
        String[] fields = spec.split(" ");
        RowSetMetaDataImpl metadata = new RowSetMetaDataImpl();
        metadata.setColumnCount(fields.length);
        for (int i = 1; i <= fields.length; i++) {
            String[] parts = fields[i - 1].split(":");
            JDBCType type = parts.length == 1 ? JDBCType.VARCHAR : JDBCType.valueOf(parts[1]);
            metadata.setColumnType(i, type.getVendorTypeNumber());
            metadata.setColumnTypeName(i, type.getName());
            metadata.setColumnName(i, parts[0]);
            metadata.setColumnLabel(i, parts[0]);
            metadata.setNullable(i, ResultSetMetaData.columnNullable);
        }

        CachedRowSet set = RowSetProvider.newFactory().createCachedRowSet();
        set.setMetaData(metadata);
        // CachedRowSet inserts at the front when the cursor is before the first row.
        for (int j = rows.size() - 1; j >= 0; j--) {
            Object[] row = rows.get(j);
            set.moveToInsertRow();
            for (int i = 0; i < fields.length; i++) {
                if (i >= row.length || row[i] == null) {
                    set.updateNull(i + 1);
                } else {
                    set.updateObject(i + 1, row[i]);
                }
            }
            set.insertRow();
            set.moveToCurrentRow();
        }
        set.beforeFirst();
        return set;
    }
}
