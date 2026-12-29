package local.iotdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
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
    private final PreviewSql preview = new PreviewSql(source, () -> ServerVersion.parse("0.13.4"));

    @Test
    void mapsDirectSeriesAndCounts() throws SQLException {
        assertEquals("SELECT `amps` AS `amps` FROM root.demo.meter",
                preview.translate("SELECT * FROM `root.demo`.`meter.amps`"));
        assertEquals("SELECT COUNT(`volts`) FROM root.demo.a.meter WHERE time > 1",
                preview.translate("select count(*) from `root.demo`.`a.meter.volts` WHERE time > 1"));
    }

    @Test
    void legacyPreviewUnquotesOnlyKnownColumnsAndPreservesFilterText() throws SQLException {
        PreviewSql legacy = new PreviewSql(source, () -> ServerVersion.parse("0.12.6"));
        assertEquals("SELECT amps AS amps FROM root.demo.meter WHERE Time > 1 AND amps > 2 ORDER BY TIME DESC LIMIT 5",
                legacy.translate("SELECT * FROM `root.demo`.`meter.amps` WHERE `Time` > 1 "
                        + "AND `amps` > 2 ORDER BY `Time` DESC LIMIT 5"));
        assertEquals("SELECT COUNT(volts) FROM root.demo.a.meter WHERE volts > 5",
                legacy.translate("SELECT COUNT(*) FROM `a.meter.volts` WHERE `volts` > 5"));
        assertEquals("SELECT amps AS amps FROM root.demo.meter WHERE amps = '`amps` ORDER BY 1'",
                legacy.translate("SELECT * FROM meter.amps WHERE `amps` = '`amps` ORDER BY 1'"));
        String nativeSql = "SELECT `amps` FROM root.demo.meter";
        assertEquals(nativeSql, legacy.translate(nativeSql));
    }

    @Test
    void allowsChinesePathNodesOnLegacyServers() throws SQLException {
        PreviewSql legacy = new PreviewSql(
                () -> Collections.singletonList(new Series("root.示例.产线.点位1.s0", "root.示例", "DOUBLE")),
                () -> ServerVersion.parse("0.12.6"));
        assertEquals("SELECT s0 AS s0 FROM root.示例.产线.点位1",
                legacy.translate("SELECT * FROM `root.示例`.`产线.点位1.s0`"));
    }

    @Test
    void resolvesFullRelativePathsAndRejectsAmbiguousCatalogs() throws SQLException {
        PreviewSql deep = new PreviewSql(() -> Arrays.asList(
                new Series("root.demo.point.s0", "root.demo", "FLOAT"),
                new Series("root.demo.a.b.c.d.point.s0", "root.demo", "FLOAT"),
                new Series("root.other.point.s0", "root.other", "FLOAT")), () -> ServerVersion.parse("0.12.6"));
        assertEquals("SELECT s0 AS s0 FROM root.demo.a.b.c.d.point",
                deep.translate("SELECT * FROM `root.demo`.`a.b.c.d.point.s0`"));
        assertEquals("SELECT s0 AS s0 FROM root.other.point",
                deep.translate("SELECT * FROM `root.other`.`point.s0`"));
        assertThrows(SQLException.class, () -> deep.translate("SELECT * FROM `point.s0`"));
        assertEquals("SELECT * FROM meter.volts", preview.translate("SELECT * FROM meter.volts"));
    }

    @Test
    void refusesUnsupportedQuotedNodes() {
        PreviewSql special = new PreviewSql(
                () -> Collections.singletonList(new Series("root.demo.meter-a.amps", "root.demo", "INT32")),
                () -> ServerVersion.parse("0.12.6"));
        assertThrows(SQLException.class, () -> special.translate("SELECT * FROM meter-a.amps"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SHOW TIMESERIES", "SELECT amps FROM root.demo.meter LIMIT 10",
            "SELECT * FROM root.demo.unknown", "COUNT TIMESERIES", "LIST USER"})
    void keepsNativeSql(String sql) throws SQLException {
        assertEquals(sql, preview.translate(sql));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DELETE FROM root.demo.meter.amps WHERE time = 1",
            "INSERT INTO root.demo.meter(time,amps) VALUES(1,2)", "SET STORAGE GROUP TO root.demo",
            "CREATE TIMESERIES root.demo.meter.amps WITH DATATYPE=INT32, ENCODING=PLAIN",
            "SELECT amps INTO root.copy.meter FROM root.demo.meter"})
    void passesNativeWritesThroughUnchanged(String sql) throws SQLException {
        assertEquals(sql, preview.translate(sql));
    }
}
