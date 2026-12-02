package com.gamestock.backend.market;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * 봇 배치가 멈춘 채로 남는 것을 잡는다.
 *
 * 2026-11-04와 2026-12-02에 Oracle MySQL 자동 업그레이드로 DB가 재시작된 뒤, 매칭 소유권과 시장 정비는
 * 스스로 복구됐지만 봇 배치만 프로세스 안에서 멈춘 채로 남았다. 헬스 체크는 정상이었고 재시작해야만 풀렸다.
 *
 * 봇 배치는 관리자가 봇을 멈춰도 빈 결과로 계속 완료되므로, DB와 매칭 소유권이 정상인데 완료가 끊기면
 * 파이프라인이 막힌 것이다. 그 상태가 stall-ms를 넘으면 준비 상태를 503으로 바꿔 외부 감시가 알리게 하고,
 * 관련 스레드의 스택을 한 번 남긴다. restart-ms를 넘으면 프로세스를 끝내 systemd(Restart=always)가 다시 띄운다.
 *
 * 재시작은 이 프로세스에서 봇 배치가 한 번이라도 완료된 뒤에만 한다. 처음부터 안 되는 문제는 재시작으로
 * 풀리지 않으므로 재시작을 반복하지 않고 준비 상태와 로그로만 알린다.
 */
@Component
public class BotStallWatchdog {
    private static final Logger log = LoggerFactory.getLogger(BotStallWatchdog.class);
    private static final long HALT_AFTER_EXIT_MS = 60_000;

    private final MarketService market;
    private final OrderService orders;
    private final PersistenceWorker persistence;
    private final JdbcTemplate jdbc;
    private final long stallMillis;
    private final long restartMillis;
    private final boolean restartEnabled;
    private final LongSupplier nanos;
    private final Runnable restart;
    private final long startedNanos;
    private final AtomicBoolean restarting = new AtomicBoolean();

    /** 봇이 일할 수 없던 마지막 시각. DB가 오래 내려가 있다 돌아와도 그 시간을 정지로 세지 않는다. */
    private volatile long lastIneligibleNanos;
    private volatile boolean stalled;
    private volatile long lastAgeMillis;
    private boolean reported;

    @org.springframework.beans.factory.annotation.Autowired
    public BotStallWatchdog(MarketService market, OrderService orders, PersistenceWorker persistence, JdbcTemplate jdbc,
                            @Value("${market.bot-watchdog.stall-ms:60000}") long stallMillis,
                            @Value("${market.bot-watchdog.restart-ms:180000}") long restartMillis,
                            @Value("${market.bot-watchdog.restart-enabled:true}") boolean restartEnabled) {
        this(market, orders, persistence, jdbc, stallMillis, restartMillis, restartEnabled, System::nanoTime, BotStallWatchdog::exitForRestart);
    }

    BotStallWatchdog(MarketService market, OrderService orders, PersistenceWorker persistence, JdbcTemplate jdbc,
                     long stallMillis, long restartMillis, boolean restartEnabled, LongSupplier nanos, Runnable restart) {
        if (stallMillis <= 0 || restartMillis < stallMillis) throw new IllegalArgumentException("restart-ms must be at least stall-ms");
        this.market = market;
        this.orders = orders;
        this.persistence = persistence;
        this.jdbc = jdbc;
        this.stallMillis = stallMillis;
        this.restartMillis = restartMillis;
        this.restartEnabled = restartEnabled;
        this.nanos = nanos;
        this.restart = restart;
        this.startedNanos = nanos.getAsLong();
        this.lastIneligibleNanos = startedNanos;
    }

    /** 준비 상태 점검이 읽는다. */
    public boolean stalled() { return stalled; }

    public Map<String, Object> status() {
        return Map.of("stalled", stalled, "lastBatchAgeMs", lastAgeMillis);
    }

    /**
     * 공용 스케줄러 풀(spring.task.scheduling.pool.size)이 아닌 전용 스레드에서 돈다. 봇 배치 작업도 그 풀에서 돌기 때문에,
     * 풀의 스레드가 전부 DB 대기나 주문 결과 대기에 묶이면 봇과 감시기가 함께 멈춰 아무것도 알리지 못한다.
     */
    private ScheduledExecutorService timer;

    @PostConstruct
    public synchronized void start() {
        if (timer != null) return;
        timer = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "bot-stall-watchdog");
            thread.setDaemon(true);
            return thread;
        });
        timer.scheduleWithFixedDelay(this::scheduledCheck, 5, 5, TimeUnit.SECONDS);
    }

    @PreDestroy
    public synchronized void stop() {
        if (timer != null) timer.shutdownNow();
        timer = null;
    }

    public void scheduledCheck() {
        // scheduleWithFixedDelay는 예외 하나로 이후 실행을 모두 멈춘다. 무엇이 와도 삼킨다.
        try { check(); }
        catch (Throwable error) { log.warn("Bot stall check failed", error); }
    }

    synchronized void check() {
        long now = nanos.getAsLong();
        if (!eligible()) {
            lastIneligibleNanos = now;
            stalled = false;
            reported = false;
            return;
        }
        long lastSuccess = orders.lastBotSuccessNanos();
        boolean succeeded = lastSuccess != 0;
        // nanoTime 값은 음수일 수 있으므로 크기 대신 차이로 비교한다. lastIneligibleNanos는 시작 시각 이후 값이다.
        long baseline = succeeded && lastSuccess - lastIneligibleNanos > 0 ? lastSuccess : lastIneligibleNanos;
        long age = TimeUnit.NANOSECONDS.toMillis(now - baseline);
        lastAgeMillis = TimeUnit.NANOSECONDS.toMillis(now - (succeeded ? lastSuccess : startedNanos));
        stalled = age >= stallMillis;
        if (!stalled) { reported = false; return; }
        if (!reported) {
            reported = true;
            log.error("Bot batches have not completed for {} ms while the database and matching ownership are healthy. Thread state follows.\n{}",
                    age, pipelineThreads());
        }
        if (age >= restartMillis && succeeded && restartEnabled && restarting.compareAndSet(false, true)) {
            log.error("Bot batches are still stalled after {} ms; exiting so systemd restarts the backend", age);
            restart.run();
        }
    }

    /** DB·소유권·저장 공간 문제는 재시작으로 풀리지 않고 이미 따로 알린다. 그때는 정지로 세지 않는다. */
    private boolean eligible() {
        if (!market.matchingEnabled() || !market.batchBotsEnabled() || !market.ownerAvailable() || !persistence.acceptingWrites()) return false;
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static String pipelineThreads() {
        StringBuilder out = new StringBuilder();
        for (var entry : Thread.getAllStackTraces().entrySet()) {
            Thread thread = entry.getKey();
            String name = thread.getName();
            if (!(name.startsWith("market-persistence") || name.startsWith("matching-engine") || name.startsWith("scheduling")
                    || name.startsWith("human-order-batches") || name.startsWith("matching-ownership"))) continue;
            out.append('"').append(name).append("\" ").append(thread.getState()).append('\n');
            StackTraceElement[] frames = entry.getValue();
            for (int i = 0; i < Math.min(25, frames.length); i++) out.append("    at ").append(frames[i]).append('\n');
        }
        return out.toString();
    }

    /** 종료 훅이 막힌 스레드에 걸려도 끝나도록 일정 시간 뒤 강제로 멈춘다. */
    private static void exitForRestart() {
        Thread halt = new Thread(() -> {
            try { Thread.sleep(HALT_AFTER_EXIT_MS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            Runtime.getRuntime().halt(1);
        }, "bot-stall-halt");
        halt.setDaemon(true);
        halt.start();
        new Thread(() -> System.exit(1), "bot-stall-restart").start();
    }
}
