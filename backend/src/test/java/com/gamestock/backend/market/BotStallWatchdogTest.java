package com.gamestock.backend.market;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BotStallWatchdogTest {
    private final MarketService market = mock(MarketService.class);
    private final OrderService orders = mock(OrderService.class);
    private final PersistenceWorker persistence = mock(PersistenceWorker.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    // nanoTime은 음수에서 시작할 수 있다. 비교가 크기에 기대지 않는지 함께 확인한다.
    private final AtomicLong clock = new AtomicLong(-5_000_000_000L);
    private final AtomicInteger restarts = new AtomicInteger();
    private BotStallWatchdog watchdog;

    @BeforeEach void healthyMarket() {
        when(market.matchingEnabled()).thenReturn(true);
        when(market.batchBotsEnabled()).thenReturn(true);
        when(market.ownerAvailable()).thenReturn(true);
        when(persistence.acceptingWrites()).thenReturn(true);
        when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        watchdog = new BotStallWatchdog(market, orders, persistence, jdbc, 60_000, 180_000, true, clock::get, restarts::incrementAndGet);
    }

    private void advance(long millis) { clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(millis)); }
    /** OrderService records a finish at nanoTime 0 as 1, so 0 always means "never". */
    private void batchCompleted() { long now = clock.get(); when(orders.lastBotSuccessNanos()).thenReturn(now == 0 ? 1 : now); }

    @Test void completingBatchesNeverCountAsAStall() {
        for (int i = 0; i < 100; i++) {
            advance(5_000);
            batchCompleted();
            watchdog.check();
            assertFalse(watchdog.stalled());
        }
        assertEquals(0, restarts.get());
    }

    @Test void aPipelineThatStopsAfterWorkingIsReportedThenRestarted() {
        advance(5_000);
        batchCompleted();
        watchdog.check();
        advance(59_000);
        watchdog.check();
        assertFalse(watchdog.stalled());
        advance(2_000);
        watchdog.check();
        assertTrue(watchdog.stalled());
        assertEquals(0, restarts.get());
        advance(120_000);
        watchdog.check();
        assertEquals(1, restarts.get());
        advance(60_000);
        watchdog.check();
        assertEquals(1, restarts.get(), "a single stall restarts the process once");
    }

    @Test void recoveryClearsTheStall() {
        advance(5_000);
        batchCompleted();
        advance(70_000);
        watchdog.check();
        assertTrue(watchdog.stalled());
        batchCompleted();
        watchdog.check();
        assertFalse(watchdog.stalled());
    }

    @Test void databaseOutageTimeIsNotCountedAsABotStall() {
        advance(5_000);
        batchCompleted();
        when(market.ownerAvailable()).thenReturn(false);
        for (int i = 0; i < 60; i++) { advance(5_000); watchdog.check(); }
        assertFalse(watchdog.stalled());
        when(market.ownerAvailable()).thenReturn(true);
        advance(5_000);
        watchdog.check();
        assertFalse(watchdog.stalled(), "five minutes of DB recovery must not trip the watchdog at once");
        advance(60_000);
        watchdog.check();
        assertTrue(watchdog.stalled());
    }

    @Test void failedDatabaseProbeAndPausedStorageAreNotStalls() {
        advance(5_000);
        batchCompleted();
        when(jdbc.queryForObject("SELECT 1", Integer.class)).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("down"));
        advance(400_000);
        watchdog.check();
        assertFalse(watchdog.stalled());
        reset(jdbc);
        when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        when(persistence.acceptingWrites()).thenReturn(false);
        advance(400_000);
        watchdog.check();
        assertFalse(watchdog.stalled());
        assertEquals(0, restarts.get());
    }

    @Test void aProcessThatNeverCompletedABatchIsReportedButNotRestartedInALoop() {
        advance(400_000);
        watchdog.check();
        assertTrue(watchdog.stalled());
        assertEquals(0, restarts.get());
    }

    @Test void restartCanBeDisabled() {
        var reportOnly = new BotStallWatchdog(market, orders, persistence, jdbc, 60_000, 180_000, false, clock::get, restarts::incrementAndGet);
        advance(5_000);
        batchCompleted();
        advance(400_000);
        reportOnly.check();
        assertTrue(reportOnly.stalled());
        assertEquals(0, restarts.get());
    }

    @Test void rejectsARestartDelayShorterThanTheStallDelay() {
        assertThrows(IllegalArgumentException.class,
                () -> new BotStallWatchdog(market, orders, persistence, jdbc, 60_000, 30_000, true, clock::get, () -> { }));
    }

    @Test void anUnexpectedErrorDoesNotStopTheScheduledCheck() {
        when(market.matchingEnabled()).thenThrow(new AssertionError("unexpected"));
        assertDoesNotThrow(watchdog::scheduledCheck);
    }

    @Test void runsOnItsOwnThreadInsteadOfTheSharedSchedulerPool() throws Exception {
        watchdog.start();
        try {
            assertTrue(Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().equals("bot-stall-watchdog") && t.isDaemon()));
        } finally { watchdog.stop(); }
    }
}
