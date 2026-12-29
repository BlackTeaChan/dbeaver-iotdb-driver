package local.iotdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PreviewSqlTest {
    private final PreviewSql.SeriesSource source = () -> Arrays.asList(
            new Series("root.demo.a.meter.volts", "root.demo", "FLOAT"),
            new Series("root.demo.b.meter.volts", "root.demo", "FLOAT"),
            new Series("root.demo.meter.amps", "root.demo", "DOUBLE"));

    @Test
    void mapsDirectSeriesAndCounts() throws SQLException {
        assertEquals("SELECT `amps` AS `amps` FROM root.demo.meter",
                PreviewSql.translate("SELECT * FROM `root.demo`.直属测点.`meter.amps`", source));
        assertEquals("SELECT COUNT(`volts`) FROM root.demo.a.meter WHERE time > 1",
                PreviewSql.translate("select count(*) from a.`meter.volts` WHERE time > 1", source));
    }

    @Test
    void refusesAmbiguousNamesAndQuotedNodes() {
        assertThrows(SQLException.class, () -> PreviewSql.translate("SELECT * FROM meter.volts", source));
        assertThrows(SQLException.class, () -> PreviewSql.translate("SELECT * FROM meter-a.amps",
                () -> Collections.singletonList(new Series("root.demo.meter-a.amps", "root.demo", "INT32"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SHOW TIMESERIES", "SELECT amps FROM root.demo.meter LIMIT 10",
            "SELECT * FROM root.demo.unknown", "COUNT TIMESERIES", "LIST USER"})
    void keepsNativeSql(String sql) throws SQLException {
        assertEquals(sql, PreviewSql.translate(sql, source));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DELETE FROM root.demo.**", "INSERT INTO root.demo.meter(time,amps) VALUES(1,2)",
            "SELECT amps INTO root.copy.meter FROM root.demo.meter", "SHOW TIMESERIES; DROP USER demo"})
    void blocksWritesAndMultipleStatements(String sql) {
        assertThrows(SQLFeatureNotSupportedException.class, () -> PreviewSql.translate(sql, source));
    }
}
