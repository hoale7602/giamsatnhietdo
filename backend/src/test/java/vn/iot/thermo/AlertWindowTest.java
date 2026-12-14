package vn.iot.thermo;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class AlertWindowTest {
    private Dtos.Measurement sample(long at, Double value) { return new Dtos.Measurement("esp", value != null, value, at, at); }
    @Test void requiresFiveFullMinutesAndAveragesAllTwoSecondSamples() {
        var window = new AlertWindow(1, 5);
        for (int at = 0; at < 300_000; at += 2000) window.accept(sample(at, at < 150_000 ? 29.0 : 33.0));
        assertThat(window.ready()).isFalse();
        window.accept(sample(300_000, 33.0));
        assertThat(window.ready()).isTrue();
        assertThat(window.size()).isEqualTo(151);
        assertThat(window.average()).isCloseTo((75 * 29.0 + 76 * 33.0) / 151, within(1e-10));
        window.accept(sample(302_000, 33.0));
        assertThat(window.size()).isEqualTo(151);
    }
    @Test void duplicateAndLateSamplesDoNotChangeAverageOrReadiness() {
        var window = new AlertWindow(1, 1);
        window.accept(sample(10_000, 25.0)); window.accept(sample(12_000, 27.0));
        window.accept(sample(10_000, 100.0)); window.accept(sample(11_000, 110.0)); window.accept(sample(12_000, null));
        assertThat(window.size()).isEqualTo(2); assertThat(window.average()).isEqualTo(26.0);
    }
    @Test void gapAndSensorErrorRequireAFreshFullWindow() {
        var window = new AlertWindow(1, 1);
        for (long at = 0; at <= 60_000; at += 2000) window.accept(sample(at, 31.0));
        assertThat(window.ready()).isTrue();
        window.accept(sample(62_000, null)); assertThat(window.ready()).isFalse();
        window.accept(sample(64_000, 31.0)); assertThat(window.collectedSeconds()).isZero();
        window.accept(sample(74_000, 31.0)); assertThat(window.size()).isEqualTo(1);
        window.expire(84_000); assertThat(window.noData()).isTrue();
        window.accept(sample(86_000, 31.0)); assertThat(window.ready()).isFalse();
    }
    @Test void supportsOneHourWithoutUnboundedGrowth() {
        var window = new AlertWindow(1, 60);
        for (long at = 0; at <= 3_660_000; at += 2000) window.accept(sample(at, 31.0));
        assertThat(window.ready()).isTrue(); assertThat(window.size()).isEqualTo(1801); assertThat(window.average()).isEqualTo(31.0);
    }
}
