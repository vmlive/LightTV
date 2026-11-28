package cn.ihoop.lighttv;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;

import org.junit.Test;

public final class StartupReserveTest {
    @Test
    public void startsAsSoonAsTheFccBurstFillsTheReserve() {
        LivePlayback.StartupReserve reserve = new LivePlayback.StartupReserve();
        assertFalse(reserve.canStart(650_000, C.TIME_UNSET, 4200));
        assertTrue(reserve.canStart(1_800_000, C.TIME_UNSET, 4350));
    }

    @Test
    public void capsExtraWaitEvenWhenTheStreamFallsShortOfTheTarget() {
        LivePlayback.StartupReserve reserve = new LivePlayback.StartupReserve();
        assertFalse(reserve.canStart(650_000, C.TIME_UNSET, 4200));
        assertFalse(reserve.canStart(1_300_000, C.TIME_UNSET, 4999));
        assertTrue(reserve.canStart(1_300_000, C.TIME_UNSET, 5000));
    }

    @Test
    public void respectsExplicitLowLatencyOffset() {
        LivePlayback.StartupReserve reserve = new LivePlayback.StartupReserve();
        assertTrue(reserve.canStart(600_000, 1_200_000, 4200));
    }
}
