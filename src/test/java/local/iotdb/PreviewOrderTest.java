package local.iotdb;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.SQLException;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PreviewOrderTest {
    private static final String GRID = "SELECT * FROM `root.demo`.`line`.`meter.s0`";
    private static final String NATIVE = "SELECT `s0` AS `s0` FROM root.demo.line.meter";

    private static void check(String tail, String expected) throws SQLException {
        Series series = new Series("root.demo.line.meter.s0", "root.demo", "BOOLEAN");
        PreviewSql.SeriesSource source = () -> Collections.singletonList(series);
        for (String version : new String[]{"0.12.6", "0.13.4"}) {
            PreviewSql preview = new PreviewSql(source, () -> ServerVersion.parse(version));
            String translated = preview.translate(GRID + tail);
            String projection = version.equals("0.12.6") ? NATIVE.replace("`", "") : NATIVE;
            assertEquals(projection + expected, translated);
            assertEquals(translated, preview.translate(translated));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", ";", " LIMIT 200 OFFSET 200", " WHERE time>=1 limit 3;", " WHERE s0=true",
            " WHERE s0 = 'order by 1 desc' limit 20", " WHERE s0 = 'it''s ORDER BY `Time`' offset 3",
            " ORDER BY TIME DESC", " order by time asc limit 5"
    })
    void keepsOriginalOrderAndFilters(String tail) throws SQLException {
        check(tail, tail);
    }

    @Test
    void honorsManualSortWithBackticks() throws SQLException {
        check(" ORDER BY `Time` ASC", " ORDER BY TIME ASC");
    }

    @Test
    void honorsManualSortWithDoubleQuotes() throws SQLException {
        check(" ORDER BY \"Time\" DESC LIMIT 10", " ORDER BY TIME DESC LIMIT 10");
    }

    @Test
    void honorsManualSortByColumnNumber() throws SQLException {
        check(" ORDER BY 1 DESC", " ORDER BY TIME DESC");
    }

    @Test
    void ignoresOrderTextInsideAFilter() throws SQLException {
        check(" WHERE s0='order by 1' order by `time` asc", " WHERE s0='order by 1' order by TIME asc");
    }
}
