package kr.noteblock.notevocal.voice;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class OverloadMeterTest {
    @Test
    void trippsOnceWhenAQuarterSecondOfBlocksIsLate() {
        OverloadMeter m = new OverloadMeter();
        for (int i = 0; i < 1000; i++) assertFalse(m.record(2, 5.3), "fast blocks never trip");
        int trips = 0;
        for (int i = 0; i < 50; i++) if (m.record(7, 5.3)) trips++;
        assertEquals(1, trips);
        assertTrue(m.tripped());
        assertFalse(m.record(9, 5.3), "it does not trip a second time");
    }

    @Test
    void occasionalSpikesDoNotTrip() {
        OverloadMeter m = new OverloadMeter();
        for (int i = 0; i < 5000; i++) assertFalse(m.record(i % 20 == 0 ? 12 : 2, 5.3), "1 late block in 20 is 10 of 200");
        assertFalse(m.tripped());
    }
}
