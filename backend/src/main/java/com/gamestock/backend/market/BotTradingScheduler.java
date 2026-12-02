package com.gamestock.backend.market;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;


/** Each bot draws its own next action time after completing its previous action. */
@Component
public class BotTradingScheduler {
    private static final Logger log = LoggerFactory.getLogger(BotTradingScheduler.class);
    private final MarketService market;
    private final TaskScheduler scheduler;
    private OrderService orders;
    private final List<ScheduledFuture<?>> tasks = new ArrayList<>();
    /** ApplicationReadyEvent를 받았는가. 그 전에는 재시도가 시작을 앞지르지 않는다. */
    private boolean ready;
    /** 시작 절차가 끝까지 갔는가. 봇 작업이 0개인 설정도 다시 시도하지 않도록 따로 센다. */
    private boolean scheduled;

    public BotTradingScheduler(MarketService market, TaskScheduler scheduler) {
        this.market = market;
        this.scheduler = scheduler;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public BotTradingScheduler(MarketService market,TaskScheduler scheduler,OrderService orders) {
        this(market,scheduler);this.orders=orders;
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        ready = true;
        if (scheduled || !tasks.isEmpty() || !market.matchingEnabled()) return;
        List<String> codes;
        try { codes = market.botStockCodes(); }
        catch (RuntimeException error) {
            // 종목 목록을 못 읽었다고 봇 작업을 아예 등록하지 않으면 프로세스를 재시작할 때까지 시장이 멈춘다.
            log.error("Could not load stock codes; bot tasks will be scheduled once the database answers", error);
            return;
        }
        try { if(market.ownerAvailable()) market.maintainScheduledMarket(); }
        catch (RuntimeException error) { log.error("Initial market maintenance failed; bot tasks will still be scheduled",error); }
        for (String code : codes) {
            try {
                if(market.ownerAvailable()&&market.batchBotsEnabled()&&market.activeSimulation())market.liquidityBotAction(code,"BOTH");
            } catch (RuntimeException error) { log.warn("Initial liquidity refresh failed for {}",code,error); }
            if(!market.inlineLiquidity())schedule("liquidity:" + code, () -> market.liquidityBotAction(code, "BOTH"));
        }
        if(market.batchBotsEnabled()) {
            for(int i=0;i<market.batchShardCount();i++) {
                final int shard=i;
                ScheduledFuture<?> task=scheduler.schedule(()->{
                    try{if(market.ownerAvailable()&&market.botWorkDue("batch:"+shard)){
                        if(orders==null)market.participantBatch(shard);
                        else orders.submitBotBatch(shard).exceptionally(error->{
                            if(ownerUnavailable(error)) log.debug("Bot shard {} is waiting for matching ownership",shard);
                            else log.warn("Bot batch failed for shard {}",shard,error);
                            return null;
                        });
                    }}
                    catch(org.springframework.dao.CannotAcquireLockException retry){log.debug("Retrying funded bot decisions for shard {}",shard);}
                    catch(RuntimeException error){log.error("Participant batch rolled back for shard "+shard,error);}
                },context->{
                    Instant finished=context.lastCompletion(),began=context.lastActualExecution();
                    if(finished==null||began==null)return context.getClock().instant();
                    Instant due=began.plusMillis(market.participantCadenceMillis());
                    return due.isAfter(finished)?due:finished.plusMillis(5);
                });
                if(task!=null)tasks.add(task);
            }
        } else for (String username : market.participantBotUsernames()) {
            schedule(username, () -> market.participantBotAction(username));
        }
        scheduled = true;
        log.info("Started {} bot tasks for {} participants and {} matching groups",tasks.size(),market.participantBotUsernames().size(),market.batchShardCount());
    }

    /** 시작 때 DB가 응답하지 않아 봇 작업을 등록하지 못했으면 다시 시도한다. */
    @Scheduled(fixedDelay=10000, initialDelay=10000)
    public void retryStart() {
        synchronized (this) { if (!ready || scheduled) return; }
        try { start(); }
        catch (RuntimeException error) { log.warn("Retrying bot task startup failed", error); }
    }

    @Scheduled(fixedDelay=500)
    public void maintain() {
        try {market.maintainScheduledMarket();}
        catch(RuntimeException error){log.error("Scheduled market maintenance failed",error);}
    }

    private void schedule(String name, Runnable action) {
        ScheduledFuture<?> task = scheduler.schedule(() -> {
            try {
                if(market.ownerAvailable()&&market.claimLegacyBotWork(name))action.run();
            } catch (RuntimeException error) {
                if(ownerUnavailable(error)) log.debug("Bot action {} is waiting for matching ownership",name);
                else log.warn("Bot action failed for {}", name, error);
            }
        }, context -> {
            Instant base = context.lastCompletion();
            if (base == null) base = context.getClock().instant();
            return base.plusMillis(market.activeSimulation()?market.nextBotDelay(name):market.participantCadenceMillis());
        });
        if (task != null) tasks.add(task);
    }

    @PreDestroy
    public synchronized void stop() {
        for (ScheduledFuture<?> task : tasks) task.cancel(false);
        tasks.clear();
        ready = false;
    }

    public synchronized Map<String,Object> runtimeStatus() {
        return Map.of("started",!tasks.isEmpty(),"tasks",tasks.size());
    }

    private static boolean ownerUnavailable(Throwable error) {
        Throwable cause=error;
        while(cause instanceof java.util.concurrent.CompletionException && cause.getCause()!=null) cause=cause.getCause();
        return cause instanceof org.springframework.web.server.ResponseStatusException response
                && response.getStatusCode().value()==503;
    }
}
