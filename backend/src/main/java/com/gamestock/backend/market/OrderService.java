package com.gamestock.backend.market;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.gamestock.backend.market.MarketModels.*;

/** Transport-independent admission. Human FIFO is drained ahead of future bot ticks;
 * at most 200 independent human orders share a transaction, with a 2 ms collection window.
 */
@Service
public class OrderService {
    private record Pending(OrderBatch.Command command,CompletableFuture<OrderResult> result,Long cancelId,CompletableFuture<Void> cancelled){
        Pending(OrderBatch.Command command,CompletableFuture<OrderResult> result){this(command,result,null,null);}
        CompletableFuture<?> future(){return cancelId==null?result:cancelled;}
    }
    private final MarketService market;
    private final PersistenceWorker persistence;
    private final MarketMetrics metrics;
    private final ApplicationEventPublisher events;
    private final ArrayBlockingQueue<Pending> humans=new ArrayBlockingQueue<>(2048);
    private record BotRequest(int shard,CompletableFuture<List<BotActivityEngine.Activity>> result,long queuedAt){}
    /** One request per group, in arrival order, with only one bot database write in flight. */
    private final Map<Integer,BotRequest> botRequests=new LinkedHashMap<>();
    private Integer activeBotShard;
    private final AtomicBoolean running=new AtomicBoolean(true);
    /** System.nanoTime() of the last bot write that finished without error; 0 until the first one. */
    private volatile long lastBotSuccessNanos;
    /** 영속화 작업 하나를 기다리는 최대 시간. 재시도 4회(트랜잭션 15초씩)보다 길게 잡는다. */
    static final long PERSISTENCE_WAIT_MS=90_000;
    /** 주문 결과를 기다리는 쪽(손절 감시·마진콜 같은 스케줄러 스레드)이 영원히 막히지 않도록 하는 마지막 시한. */
    static final long ORDER_DEADLINE_MS=120_000;
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(OrderService.class);
    private static final ScheduledThreadPoolExecutor DEADLINES=deadlineTimer();
    private static ScheduledThreadPoolExecutor deadlineTimer(){
        var timer=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"order-deadlines");t.setDaemon(true);return t;});
        timer.setRemoveOnCancelPolicy(true);return timer;
    }
    /** 시한 안에 끝나지 않은 결과를 '처리 중, 내역 확인' 오류로 끝낸다. 늦게 끝난 실제 결과는 무시된다. */
    static <T> CompletableFuture<T> withDeadline(CompletableFuture<T> future,long millis){
        if(future.isDone())return future;
        var timer=DEADLINES.schedule(()->{future.completeExceptionally(PersistenceWorker.unavailable());},millis,TimeUnit.MILLISECONDS);
        future.whenComplete((value,error)->timer.cancel(false));
        return future;
    }
    private final ExecutorService admission=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"human-order-batches");t.setDaemon(true);return t;});
    public OrderService(MarketService market,PersistenceWorker persistence,MarketMetrics metrics,ApplicationEventPublisher events){
        this.market=market;this.persistence=persistence;this.metrics=metrics;this.events=events;
        admission.execute(this::drain);
    }
    public CompletableFuture<OrderResult> submit(long userId,OrderRequest request){
        var result=new CompletableFuture<OrderResult>();
        try{market.requireMatchingOwner();validate(request);}
        catch(RuntimeException error){reject(userId,result,error);return result;}
        metrics.add("human.orders",1);
        if(!running.get()||!humans.offer(new Pending(new OrderBatch.Command(userId,request),result)))reject(userId,result,PersistenceWorker.unavailable());
        metrics.gauge("human.pending",humans.size());return withDeadline(result,ORDER_DEADLINE_MS);
    }
    public CompletableFuture<Void> cancel(long userId,long orderId){
        var result=new CompletableFuture<Void>();
        try{market.requireMatchingOwner();if(orderId<=0)throw new IllegalArgumentException("주문 번호를 확인해 주세요.");}
        catch(RuntimeException error){reject(userId,result,error);return result;}
        if(!running.get()||!humans.offer(new Pending(new OrderBatch.Command(userId,null),null,orderId,result)))
            reject(userId,result,PersistenceWorker.unavailable());
        return withDeadline(result,ORDER_DEADLINE_MS);
    }
    public CompletableFuture<Integer> cancelAll(long userId) {
        try {
            market.requireMatchingOwner();
            return withDeadline(persistence.submit(UUID.randomUUID().toString(), Integer.class, 1, () -> market.cancelAllOrders(userId)), ORDER_DEADLINE_MS);
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
    }
    public CompletableFuture<List<BotActivityEngine.Activity>> submitBotBatch(int shard){
        if(shard<0||shard>=4)throw new IllegalArgumentException("Invalid bot shard");
        BotRequest request;
        synchronized(botRequests){
            if(!running.get()||!persistence.acceptingWrites())return CompletableFuture.completedFuture(List.of());
            request=botRequests.get(shard);
            if(request!=null){metrics.add("bot.coalesced",1);return request.result();}
            request=new BotRequest(shard,new CompletableFuture<>(),System.nanoTime());
            botRequests.put(shard,request);metrics.gauge("bot.pendingGroups",botRequests.size());
        }
        dispatchNextBot();
        return request.result();
    }
    private void dispatchNextBot(){
        if(!running.get()||!persistence.acceptingWrites()){rejectQueuedBots();return;}
        BotRequest request;
        synchronized(botRequests){
            if(!running.get()||activeBotShard!=null||botRequests.isEmpty())return;
            request=botRequests.values().iterator().next();activeBotShard=request.shard();
        }
        long started=System.nanoTime();metrics.timing("bot.queue.wait",started-request.queuedAt());
        var retryPlan=new java.util.concurrent.atomic.AtomicReference<BotBatchPlan>();
        try {
            persistence.submitBot(request.shard(),UUID.randomUUID().toString(),BotActivityEngine.Activity[].class,1,()->
                market.participantBatch(request.shard(),retryPlan).toArray(BotActivityEngine.Activity[]::new)
            ).whenComplete((activity,error)->finishBot(request,activity,error,started));
        } catch (RuntimeException error) {
            finishBot(request,null,error,started);
        }
    }
    private void finishBot(BotRequest request,BotActivityEngine.Activity[] activity,Throwable error,long started){
        // whenComplete 안에서 던진 예외는 아무도 보지 않는다. 무엇이 실패해도 대기열 자리를 비우고 결과를 끝내야
        // 다음 배치가 나간다. 그러지 않으면 activeBotShard가 남아 봇 배치가 영원히 멈춘다.
        try{
            metrics.timing("bot.batch.elapsed",System.nanoTime()-started);
            metrics.add(error==null?"bot.batches.completed":"bot.batches.failed",1);
        }catch(RuntimeException metricsError){log.warn("Bot batch metrics failed",metricsError);}
        finally{
            if(error==null){
                // 0은 아직 성공한 적 없음을 뜻한다. nanoTime이 정확히 0이면 1로 기록해 구분한다.
                long finished=System.nanoTime();lastBotSuccessNanos=finished==0?1:finished;
            }
            synchronized(botRequests){
                botRequests.remove(request.shard(),request);activeBotShard=null;
                metrics.gauge("bot.pendingGroups",botRequests.size());
            }
        }
        // Dispatch before completing client callbacks, outside the lock. No callback can hold the queue hostage.
        try{dispatchNextBot();}
        catch(RuntimeException dispatchError){log.error("Could not dispatch the next bot batch",dispatchError);}
        finally{
            if(error==null)request.result().complete(activity==null?List.of():List.of(activity));
            else request.result().completeExceptionally(error);
        }
    }
    private void rejectQueuedBots(){
        List<BotRequest> rejected=new ArrayList<>();
        synchronized(botRequests){
            var iterator=botRequests.values().iterator();
            while(iterator.hasNext()){
                BotRequest request=iterator.next();
                if(Objects.equals(activeBotShard,request.shard()))continue;
                rejected.add(request);iterator.remove();
            }
            metrics.gauge("bot.pendingGroups",botRequests.size());
        }
        rejected.forEach(request->request.result().completeExceptionally(PersistenceWorker.unavailable()));
    }
    private void drain(){
        Pending carry=null;
        while(running.get()||!humans.isEmpty()||carry!=null)try{
            Pending first=carry==null?humans.poll(100,TimeUnit.MILLISECONDS):carry;carry=null;if(first==null)continue;
            if(first.cancelId!=null){
                try{
                    awaitPersistence(persistence.submit(UUID.randomUUID().toString(),Boolean.class,1,()->{market.requireMatchingOwner();market.cancelOrder(first.cancelId,first.command.userId());return true;}));
                    first.cancelled.complete(null);
                }catch(RuntimeException error){reject(first.command.userId(),first.cancelled,error instanceof CompletionException?error.getCause():error);}
                continue;
            }
            List<Pending> batch=new ArrayList<>();batch.add(first);
            long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(2);
            while(batch.size()<200){long remaining=end-System.nanoTime();if(remaining<=0)break;Pending next=humans.poll(remaining,TimeUnit.NANOSECONDS);if(next==null)break;if(next.cancelId!=null){carry=next;break;}batch.add(next);}
            try{
                var outcomes=awaitPersistence(persistence.submit(UUID.randomUUID().toString(),OrderBatch.Outcome[].class,batch.size(),()->
                    market.submitOrders(batch.stream().map(Pending::command).toList()).toArray(OrderBatch.Outcome[]::new)));
                if(outcomes==null||outcomes.length!=batch.size())throw new IllegalStateException("Order batch returned "+(outcomes==null?"no":outcomes.length)+" outcomes for "+batch.size()+" orders");
                for(int i=0;i<batch.size();i++){
                    Pending item=batch.get(i);var outcome=outcomes[i];
                    if(outcome.error()!=null)reject(item.command.userId(),item.result,new IllegalArgumentException(outcome.error()));
                    else item.result.complete(outcome.result());
                }
            }catch(RuntimeException error){Throwable cause=error instanceof CompletionException?error.getCause():error;for(Pending item:batch)reject(item.command.userId(),item.result,cause);}
            metrics.gauge("human.pending",humans.size());
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();break;}
        // 이 스레드가 죽으면 사람 주문이 대기열에 쌓이기만 하고 아무도 처리하지 않는다. 한 건의 실패로 끝내지 않는다.
        catch(RuntimeException unexpected){log.error("Human order admission failed; continuing with the next order",unexpected);}
        if(carry!=null)carry.future().completeExceptionally(PersistenceWorker.unavailable());
        Pending pending;while((pending=humans.poll())!=null)pending.future().completeExceptionally(PersistenceWorker.unavailable());
    }
    /** 영속화 결과를 시한까지만 기다린다. 작업자 하나가 멈춰도 사람 주문 대기열 전체가 멈추지 않는다. */
    private static <T> T awaitPersistence(CompletableFuture<T> future){
        return future.orTimeout(PERSISTENCE_WAIT_MS,TimeUnit.MILLISECONDS).join();
    }
    private void reject(long user,CompletableFuture<?> result,Throwable error){
        metrics.add("human.rejected",1);
        result.completeExceptionally(error instanceof IllegalArgumentException||error instanceof org.springframework.web.server.ResponseStatusException?error:PersistenceWorker.unavailable());
        // 알림 리스너가 실패해도 주문 처리 스레드까지 끌고 가지 않는다. 메시지 없는 IllegalArgumentException은 Map.of가 거부한다.
        String message=error instanceof IllegalArgumentException&&error.getMessage()!=null?error.getMessage():"주문 내역을 확인해 주세요.";
        try{events.publishEvent(new UserMarketEvent(user,"ORDER_REJECTED",Map.of("message",message)));}
        catch(RuntimeException notifyError){log.warn("Could not publish order rejection for user {}",user,notifyError);}
    }
    static void validate(OrderRequest request){
        if(request==null||request.stockCode()==null||request.stockCode().isBlank()||request.stockCode().length()>32||request.quantity()<1||request.quantity()>1000)
            throw new IllegalArgumentException("종목과 주문 수량을 확인해 주세요.");
        if(!"BUY".equalsIgnoreCase(request.side())&&!"SELL".equalsIgnoreCase(request.side()))throw new IllegalArgumentException("주문 구분은 BUY 또는 SELL이어야 합니다.");
        if(request.orderType()!=null&&!request.orderType().isBlank()&&!"MARKET".equalsIgnoreCase(request.orderType())&&!"LIMIT".equalsIgnoreCase(request.orderType()))throw new IllegalArgumentException("주문 유형은 MARKET 또는 LIMIT이어야 합니다.");
    }
    /** BotStallWatchdog reads this to tell a stuck bot pipeline from a quiet one. */
    long lastBotSuccessNanos(){return lastBotSuccessNanos;}
    @PreDestroy public void close(){running.set(false);rejectQueuedBots();MatchingEngine.executorShutdown(admission);}
}
