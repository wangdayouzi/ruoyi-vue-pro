package cn.iocoder.yudao.module.kb.search;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KbSearchHealthTest {

    private final TestClock clock = new TestClock();
    private final KbSearchHealth health = new KbSearchHealth(clock);

    @Test
    void checksAliasOnFirstWriteAndThenOnlyEveryHalfHour() {
        assertFalse(health.checkDue(false));
        assertTrue(health.checkDue(true));
        health.checked();
        clock.seconds += 1799;
        assertFalse(health.checkDue(true));
        assertFalse(health.checkDue(false));
        clock.seconds++;
        assertTrue(health.checkDue(false));
    }

    @Test
    void backsOffAndRecoversWithoutWaitingForAnotherDocument() {
        for (int delay : new int[]{30, 60, 300, 300}) {
            health.failed("同步", "ConnectException");
            health.failed("查询", "ConnectException");
            assertEquals(delay, health.retrySeconds());
            clock.seconds += delay - 1;
            assertTrue(health.backingOff());
            assertFalse(health.checkDue(true));
            clock.seconds++;
            assertFalse(health.backingOff());
            assertTrue(health.checkDue(false));
        }
        health.checked();
        assertFalse(health.checkDue(false));
        health.failed("同步", "ConnectException");
        assertEquals(30, health.retrySeconds());
    }

    private static class TestClock extends Clock {
        long seconds;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant(), zone);
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochSecond(seconds);
        }
    }
}
