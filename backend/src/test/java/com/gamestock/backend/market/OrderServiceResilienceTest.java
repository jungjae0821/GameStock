package com.gamestock.backend.market;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 주문 처리 스레드가 죽거나 무한히 기다려 손절 감시·봇 스케줄러까지 막히는 경우를 막는다. */
class OrderServiceResilienceTest {
    private static final MarketModels.OrderRequest ORDER = new MarketModels.OrderRequest("A", "BUY", 1, "LIMIT", 10000L);

    @Test void aFailingRejectionListenerDoesNotKillTheAdmissionThread() throws Exception {
        var writer = mock(PersistenceWorker.class);
        var calls = new AtomicInteger();
        doAnswer(call -> calls.incrementAndGet() == 1
                ? CompletableFuture.failedFuture(new IllegalStateException("db"))
                : CompletableFuture.completedFuture(new OrderBatch.Outcome[]{new OrderBatch.Outcome(null, null)}))
                .when(writer).submit(anyString(), eq(OrderBatch.Outcome[].class), anyInt(), any());
        doAnswer(call -> CompletableFuture.completedFuture(true))
                .when(writer).submit(anyString(), eq(Boolean.class), anyInt(), any());
        var orders = new OrderService(mock(MarketService.class), writer, new MarketMetrics(), event -> { throw new IllegalStateException("listener down"); });
        try {
            var failed = orders.submit(1, ORDER);
            var error = assertThrows(ExecutionException.class, () -> failed.get(2, TimeUnit.SECONDS));
            assertInstanceOf(ResponseStatusException.class, error.getCause());
            // 리스너가 던져도 다음 주문과 취소가 계속 처리된다.
            assertDoesNotThrow(() -> orders.submit(1, ORDER).get(2, TimeUnit.SECONDS));
            assertDoesNotThrow(() -> orders.cancel(1, 7).get(2, TimeUnit.SECONDS));
        } finally { orders.close(); }
    }

    @Test void aBatchWithTheWrongNumberOfOutcomesIsRejectedInsteadOfLeavingOrdersOpen() {
        var writer = mock(PersistenceWorker.class);
        doAnswer(call -> CompletableFuture.completedFuture(new OrderBatch.Outcome[0]))
                .when(writer).submit(anyString(), eq(OrderBatch.Outcome[].class), anyInt(), any());
        var orders = new OrderService(mock(MarketService.class), writer, new MarketMetrics(), event -> { });
        try {
            var result = orders.submit(1, ORDER);
            var error = assertThrows(ExecutionException.class, () -> result.get(2, TimeUnit.SECONDS));
            assertInstanceOf(ResponseStatusException.class, error.getCause());
        } finally { orders.close(); }
    }

    @Test void anUnfinishedResultIsReleasedAtTheDeadline() {
        var never = new CompletableFuture<String>();
        var guarded = OrderService.withDeadline(never, 50);
        var error = assertThrows(ExecutionException.class, () -> guarded.get(2, TimeUnit.SECONDS));
        assertInstanceOf(ResponseStatusException.class, error.getCause());
    }

    @Test void aResultThatFinishesInTimeIsNotTouched() throws Exception {
        var result = new CompletableFuture<String>();
        OrderService.withDeadline(result, 100);
        result.complete("done");
        Thread.sleep(200);
        assertEquals("done", result.get());
    }

    @Test void aBotBatchSlotIsFreedEvenWhenTheNextDispatchFails() {
        var writer = mock(PersistenceWorker.class);
        when(writer.acceptingWrites()).thenReturn(true);
        var first = new CompletableFuture<BotActivityEngine.Activity[]>();
        var attempts = new AtomicInteger();
        when(writer.submitBot(anyInt(), anyString(), eq(BotActivityEngine.Activity[].class), eq(1), any())).thenAnswer(call -> {
            int attempt = attempts.incrementAndGet();
            if (attempt == 1) return first;
            if (attempt == 2) throw new IllegalStateException("executor rejected");
            return CompletableFuture.completedFuture(new BotActivityEngine.Activity[0]);
        });
        var orders = new OrderService(mock(MarketService.class), writer, new MarketMetrics(), event -> { });
        try {
            var shard0 = orders.submitBotBatch(0);
            var shard1 = orders.submitBotBatch(1);
            first.complete(new BotActivityEngine.Activity[0]);
            assertTrue(shard0.isDone() && !shard0.isCompletedExceptionally());
            assertTrue(shard1.isCompletedExceptionally());
            // 실패한 뒤에도 다음 배치가 나간다.
            assertTrue(orders.submitBotBatch(2).isDone());
            assertNotEquals(0, orders.lastBotSuccessNanos());
        } finally { orders.close(); }
    }
}
