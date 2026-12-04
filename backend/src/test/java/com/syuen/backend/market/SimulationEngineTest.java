package com.syuen.backend.market;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.syuen.backend.market.BotProfile.*;

class SimulationEngineTest {
    @Test void marketPacingSlowsOnlyCompressedLargeCapProfilesAndPreservesRisk() {
        var profile=BotProfile.activePopulation(73,100).stream()
                .filter(p->p.cancelSpeed()>10 && BotStrategyEngine.hasInventoryDemand(p)).findFirst().orElseThrow();
        var paced=profile.forMarket("UMA");
        assertEquals(profile.decisionInterval()*10,paced.decisionInterval());
        assertEquals(profile.holdingTimePreference()*10,paced.holdingTimePreference());
        assertEquals(profile.maxOrderSize(),paced.maxOrderSize());
        assertEquals(profile.positionLimit(),paced.positionLimit());
        assertEquals(profile.stopLoss(),paced.stopLoss());
        assertSame(profile,profile.forMarket("TR"));
        assertSame(paced,paced.forMarket("UMA"),"Pacing cannot compound when reusing a profile");
    }

    @Test void zeroAllocationStillAllowsSellingAnExistingPosition() {
        var engine=new BotStrategyEngine(73);
        boolean sold=false;
        for(int i=0;i<100;i++) {
            var decision=engine.decide(profile(Strategy.NOISE_RANDOM),history(0),neutral,
                    new BotStrategyEngine.Position(3,0,10000,1000,0),10000,0,10,1,"UMA",10000);
            assertTrue(decision.quantity()<=3);
            if(decision.quantity()>0) {assertEquals("SELL",decision.side());sold=true;}
        }
        assertTrue(sold);
    }

    @Test void allocationOrdersCanUseSmallLotsWithoutOvershootingTheTarget() {
        for(String code:MarketSimulationHarness.CODES)
        for(var position:List.of(new BotStrategyEngine.Position(5,1000000,10000,1000,8),
                new BotStrategyEngine.Position(8,1000000,10000,1000,5))) {
            var engine=new BotStrategyEngine(73);
            boolean traded=false;
            for(int i=0;i<100;i++) {
                var decision=engine.decide(profile(Strategy.NOISE_RANDOM),history(0),neutral,
                        position,10000,0,10,1,code,10000);
                assertTrue(decision.quantity()<=3,"A three-share need must not create a five-share round trip");
                if(decision.quantity()>0) {
                    traded=true;
                    assertEquals(position.quantity()<position.targetQuantity()?"BUY":"SELL",decision.side());
                }
            }
            assertTrue(traded,"A small funded allocation is executable instead of being discarded");
        }
    }

    @Test void alternatingBidAskPrintsDoNotExpandQuoteRiskButRealMovesStillDo() {
        var bounce=new ArrayList<PriceMetricService.Trade>();
        var trend=new ArrayList<PriceMetricService.Trade>();
        var jump=new ArrayList<PriceMetricService.Trade>();
        for(int i=0;i<=60;i++) {
            bounce.add(new PriceMetricService.Trade(i*1000L,i%2==0?9950:10050,20));
            trend.add(new PriceMetricService.Trade(i*1000L,10000+i*10,20));
            jump.add(new PriceMetricService.Trade(i*1000L,i<30?10000:10100,20));
        }
        var b=PriceMetricService.calculate(bounce,10000,9950,10050,100,100,60000);
        var t=PriceMetricService.calculate(trend,10600,10590,10610,100,100,60000);
        var j=PriceMetricService.calculate(jump,10100,10090,10110,100,100,60000);
        assertTrue(b.volatility()<.0001,"A stationary spread must not feed back into a wider spread");
        assertTrue(t.volatility()>.0008,"Directional execution risk must survive");
        assertTrue(j.volatility()>.001,"An isolated real jump must survive");
        assertEquals(10050,b.recentHigh());assertEquals(9950,b.recentLow());
        assertEquals(9950,b.lastPrice(),"No filtering of actual prints");
    }

    @Test void shortExecutionAnchorUsesPaidNotionalAndExcludesOldTrades() {
        var trades=List.of(new PriceMetricService.Trade(0,9000,1000),
                new PriceMetricService.Trade(56000,10000,9),new PriceMetricService.Trade(60000,10100,1));
        var m=PriceMetricService.calculate(trades,10100,10000,10100,100,100,60000);
        assertEquals(10010,m.executionVwap());
        assertTrue(m.referenceVwap()<9100);
        assertEquals(10100,m.lastPrice());
    }

    @Test void allocationBotsDoNotCreateRoundTripsAtTheirTarget() {
        for(String code:MarketSimulationHarness.CODES)
        for(Strategy strategy:List.of(Strategy.NOISE_FLOW,Strategy.NOISE_RANDOM,Strategy.LIQUIDITY_TAKER)) {
            var engine=new BotStrategyEngine(17);
            var p=profile(strategy);
            for(int i=0;i<200;i++) {
                var decision=engine.decide(p,history(0),neutral,
                        new BotStrategyEngine.Position(5,1000000,10000,1000,5),10000,0,10,1,code,10000);
                assertEquals(0,decision.quantity(),strategy+" must wait for a new allocation need");
            }
        }
    }

    @Test void allocationExecutionBudgetSurvivesLongHoldingHorizonsAndMarketPacing() {
        var profiles=BotProfile.activePopulation(73,6020);
        for(String code:MarketSimulationHarness.CODES) {
            var engine=new BotStrategyEngine(71);
            var m=PriceMetricService.calculate(List.of(new PriceMetricService.Trade(60000,10000,100)),
                    10000,9900,10100,100,100,60000);
            for(var p:profiles.stream().filter(BotStrategyEngine::hasInventoryDemand).limit(30).toList()) {
                for(var profile:List.of(p,p.forMarket(code))) {
                    for(var pos:List.of(new BotStrategyEngine.Position(0,1000000,0,0,8),
                            new BotStrategyEngine.Position(8,1000000,10000,0,2))) {
                        for(int attempt=0;attempt<20;attempt++) {
                            var d=engine.decide(profile,m,neutral,pos,10000,0,10,1,code,10000);
                            if(d.quantity()==0)continue;
                            assertFalse(d.market(),code+" allocation must have a finite execution budget");
                            double room=30;
                            if(d.side().equals("BUY"))assertTrue(d.limitPrice()<=10000+room+.01,code);
                            else assertTrue(d.limitPrice()>=10000-room-.01,code);
                        }
                    }
                }
            }
        }
    }

    @Test void distantResearchCannotBlockAnAllocationReductionOrReplenishment() {
        for(String code:MarketSimulationHarness.CODES) {
            var m=history(0);var p=profile(Strategy.LIQUIDITY_TAKER);
            for(boolean buy:List.of(true,false)) {
                var engine=new BotStrategyEngine(71);boolean crosses=false;
                var position=buy?new BotStrategyEngine.Position(0,1000000,0,0,8)
                        :new BotStrategyEngine.Position(8,1000000,10000,0,0);
                for(int attempt=0;attempt<200;attempt++) {
                    var d=engine.decide(p,m,neutral,position,buy?5000:25000,0,10,1,code,10000);
                    if(d.quantity()==0)continue;
                    assertFalse(d.market());
                    assertEquals(buy?"BUY":"SELL",d.side());
                    crosses|=buy?d.limitPrice()>=m.bestAsk():d.limitPrice()<=m.bestBid();
                }
                assertTrue(crosses,code+" funded allocation can execute despite distant research");
            }
        }
    }

    @Test void passivePriceDispersionNeverAddsSlippageBeyondTheOppositeTouch() {
        for(String code:MarketSimulationHarness.CODES) {
            var engine=new BotStrategyEngine(19);var m=history(0);
            int checked=0;
            for(var p:BotProfile.defaults(19)) {
                if(BotStrategyEngine.hasInventoryDemand(p))continue;
                for(int attempt=0;attempt<100;attempt++) {
                    var position=new BotStrategyEngine.Position(attempt%2==0?0:20,1000000,10000,0,5);
                    var d=engine.decide(p,m,neutral,position,10000,0,10,1,code,10000);
                    if(d.quantity()==0 || d.market())continue;
                    checked++;
                    if(d.side().equals("BUY"))assertTrue(d.limitPrice()<=m.bestAsk(),code+" passive offset must not sweep asks");
                    else assertTrue(d.limitPrice()>=m.bestBid(),code+" passive offset must not sweep bids");
                }
            }
            assertTrue(checked>0,code);
        }
    }

    @Test void pressureMovesBothQuoteSidesWithinTheFundedBand() {
        var maker=new MarketMakerEngine();
        var risk=new MarketMakerEngine.RiskBook(5000000,400,400,1200,12000000);
        var limits=new MarketMakerEngine.QuoteConstraints(8000,12000,0,0);
        var buys=maker.quotes(history(0),neutral,risk,10,1,limits,10000,1);
        var sells=maker.quotes(history(0),neutral,risk,10,1,limits,10000,-1);
        for(String side:List.of("BUY","SELL")) {
            double buyCenter=buys.stream().filter(q->q.side().equals(side)).mapToDouble(MarketMakerEngine.Quote::price).average().orElseThrow();
            double sellCenter=sells.stream().filter(q->q.side().equals(side)).mapToDouble(MarketMakerEngine.Quote::price).average().orElseThrow();
            assertTrue(buyCenter>sellCenter);
            assertTrue(buyCenter-sellCenter<=40);
        }
    }

    @Test void liquidIntradayValuationUsesConsensusAndPreservesSmallCapPolicy() {
        var m=history(0);var p=profile(Strategy.SCALPER);
        assertEquals(11500,BotStrategyEngine.valuationObservation(p,m,11000,12000,"UMA"));
        assertEquals(BotStrategyEngine.valuationObservation(p,m,11000,12000),
                BotStrategyEngine.valuationObservation(p,m,11000,12000,"TR"));
        var momentum=profile(Strategy.FAST_MOMENTUM);
        assertTrue(BotStrategyEngine.valuationObservation(momentum,m,10000,10200,"UMA")>
                BotStrategyEngine.valuationObservation(momentum,m,10000,10000,"UMA"));
    }

    @Test void desiredInventoryDoesNotExpireIntoAnAutomaticSale() {
        var engine=new BotStrategyEngine(1);
        var p=profile(Strategy.FAST_MOMENTUM);var m=history(0);
        double fresh=engine.score(p,m,neutral,new BotStrategyEngine.Position(3,1_000_000,10000,0,3),10000,0,0);
        double old=engine.score(p,m,neutral,new BotStrategyEngine.Position(3,1_000_000,10000,86_400_000,3),10000,0,0);
        assertEquals(fresh,old,"Time alone must not liquidate a desired position at the next day");
        var rising=history(10);
        double withoutProfit=engine.score(p,rising,neutral,new BotStrategyEngine.Position(3,1_000_000,0,0,3),10600,0,0);
        double profitable=engine.score(p,rising,neutral,new BotStrategyEngine.Position(3,1_000_000,8000,0,3),10600,0,0);
        assertEquals(withoutProfit,profitable,"A still-positive trend is allowed to retain its winners");
    }

    private final MarketEnvironment neutral=MarketEnvironment.neutral();
    private PriceMetricService.Metrics history(double step) {
        List<PriceMetricService.Trade> trades=new ArrayList<>();
        for(int i=0;i<=60;i++) trades.add(new PriceMetricService.Trade(i*1000L,10000+i*step,20));
        double last=10000+60*step;
        return PriceMetricService.calculate(trades,last,last-10,last+10,100,100,60000);
    }
    private BotProfile profile(Strategy strategy) {return BotProfile.create("test_01",strategy,new Random(12));}
    private double score(Strategy strategy,PriceMetricService.Metrics metrics,int position,double estimate) {
        return new BotStrategyEngine(1).score(profile(strategy),metrics,neutral,
                new BotStrategyEngine.Position(position,1000000,0,0),estimate,0,0);
    }
    @Test void valueDirectionsAreCorrectForEverySubtype() {
        var m=history(0);
        for(Strategy s:Strategy.values()) if(s.family()==Family.VALUE) {
            assertTrue(score(s,m,0,11000)>score(s,m,0,10000),s.name());
            assertTrue(score(s,m,0,9000)<score(s,m,0,10000),s.name());
        }
    }
    @Test void momentumUsesObservedReturns() {
        for(Strategy s:Strategy.values()) if(s.family()==Family.MOMENTUM) {
            assertTrue(score(s,history(10),0,1)>score(s,history(-10),0,999999),s.name());
        }
    }
    @Test void contrarianFadesOverheatedPrices() {
        for(Strategy s:Strategy.values()) if(s.family()==Family.CONTRARIAN)
            assertTrue(score(s,history(10),0,10000)<score(s,history(-10),0,10000),s.name());
    }
    @Test void inventoryPenaltyIsMonotonicWithoutRandomReversal() {
        for(Strategy s:Strategy.values()) {
            double previous=Double.POSITIVE_INFINITY;
            for(int position:List.of(0,20,50,100)) {
                double current=score(s,history(5),position,11000);
                assertTrue(current<previous,s.name()); previous=current;
            }
        }
    }
    @Test void privateValueEstimatesDifferAndUpdateSlowly() {
        var engine=new BotStrategyEngine(7);
        List<Double> values=new ArrayList<>();
        for(BotProfile p:BotProfile.defaults(7)) if(p.strategy().family()==Family.VALUE) {
            double a=engine.estimate(p,"A",10000),b=engine.estimate(p,"A",12000);
            assertTrue(b>a); assertTrue(b<12000*(1+p.valueError())); values.add(a);
        }
        assertEquals(values.size(),new HashSet<>(values).size());
    }
    @Test void valueResearchDiffersAcrossSymbolsAndIsReproducible() {
        var a=new BotStrategyEngine(42); var b=new BotStrategyEngine(42);
        var p=profile(Strategy.DEEP_VALUE);
        Set<Double> estimates=new HashSet<>();
        for(int i=0;i<15;i++) {
            double value=a.estimate(p,"S"+i,10000);
            estimates.add(value); assertEquals(value,b.estimate(p,"S"+i,10000));
        }
        assertEquals(15,estimates.size());
    }
    @Test void restingOrdersKeepPriorityUntilTheirThesisOrPriceChangesMaterially() {
        var policy=new BotOrderPolicy(); var p=profile(Strategy.DEEP_VALUE);
        var buy=new BotOrderPolicy.RestingOrder(1,"BUY",9900,99099,0);
        assertFalse(policy.shouldReplace(p,buy,new BotStrategyEngine.Decision("BUY",1,.7,5,false,9910,90000),30000,10,9900));
        assertFalse(policy.shouldReplace(p,buy,new BotStrategyEngine.Decision("HOLD",.01,.1,0,false,10000,90000),60000,10,9950));
        assertTrue(policy.shouldReplace(p,buy,new BotStrategyEngine.Decision("SELL",-2,.9,0,false,9800,90000),30000,10,9900));
        assertTrue(policy.shouldReplace(p,buy,new BotStrategyEngine.Decision("BUY",1,.7,5,false,10000,90000),30000,10,9990));
        // A different random price proposal alone must not cancel even a fast bot's best bid.
        assertFalse(policy.shouldReplace(profile(Strategy.SCALPER),buy,
                new BotStrategyEngine.Decision("BUY",1,.7,5,false,9950,8000),5000,10,9900));
    }
    @Test void patientInvestorsUsuallyCompeteInsideTheSpread() {
        var engine=new BotStrategyEngine(17); var p=profile(Strategy.CONSERVATIVE_VALUE);
        var m=PriceMetricService.calculate(List.of(),10000,9700,10300,100,100,0);
        int restingInside=0;
        for(int i=0;i<1000;i++) {
            var d=engine.decide(p,m,neutral,new BotStrategyEngine.Position(0,1000000,0,0),10000*(1+p.entryThreshold()*1.2),0,10,1);
            if(!d.market() && d.side().equals("BUY") && d.limitPrice()>m.bestBid() && d.limitPrice()<m.bestAsk()) restingInside++;
        }
        assertTrue(restingInside>500,"Patient strategies should supply competitive liquidity");
    }
    @Test void affordableValueEdgeCrossesWithACappedLimitAndCanReplaceItsOwnBestBid() {
        var engine=new BotStrategyEngine(17); var p=profile(Strategy.CONSERVATIVE_VALUE);
        var m=PriceMetricService.calculate(List.of(),10000,9960,10040,100,100,0);
        assertTrue(engine.executableEdge(p,m,"BUY",10500)>0);
        assertTrue(engine.executableEdge(p,m,"BUY",10050)<0,"Gross edge must cover fees and a risk margin");
        assertTrue(engine.executableEdge(p,m,"SELL",9500)>0);
        for(int i=0;i<30;i++) {
            var d=engine.decide(p,m,neutral,new BotStrategyEngine.Position(0,1000000,0,0),10500,0,10,1);
            assertEquals("BUY",d.side()); assertFalse(d.market()); assertEquals(m.bestAsk(),d.limitPrice());
            assertTrue(new BotOrderPolicy().shouldReplace(p,new BotOrderPolicy.RestingOrder(1,"BUY",9960,99700,0),
                    d,30000,10,9960,10040));
        }
        var costly=PriceMetricService.calculate(List.of(),10000,9400,10600,100,100,0);
        assertTrue(engine.executableEdge(p,costly,"BUY",10500)<0,"An estimate below the ask is not an executable gain");
    }
    @Test void rotatingResearchChangesPartnersAndCannotStarveAnActionableAlternative() {
        for(int size:List.of(1,2,3,5,15,16)) {
            int cursor=0,count=Math.min(3,size); Set<Integer> starts=new HashSet<>();
            for(int i=0;i<size;i++) {starts.add(cursor);cursor=BotOpportunitySelector.nextCursor(cursor,count,size);}
            assertEquals(size,starts.size(),"Every symbol gets different comparison partners");
        }
        var selector=new BotOpportunitySelector();
        var candidates=List.of(new BotOpportunitySelector.Opportunity("expensive",1000,true),
                new BotOpportunitySelector.Opportunity("ES",1.01,true),
                new BotOpportunitySelector.Opportunity("unfunded",9999,false));
        int selected=0;
        for(int i=0;i<12;i++) {
            String result=selector.select("bot",candidates);
            assertNotEquals("unfunded",result);
            if(result.equals("ES")) selected++;
        }
        assertTrue(selected>=3,"An affordable above-threshold opportunity must get a turn");
    }
    @Test void quietHistoryRetainsLongHorizonEvidenceWithoutInventingRecentActivity() {
        var trades=List.of(new PriceMetricService.Trade(0,10000,100),new PriceMetricService.Trade(240000,10200,1));
        var m=PriceMetricService.calculate(trades,10200,10190,10210,100,100,360000);
        assertEquals(0,m.volume()); assertEquals(0,m.volatility()); assertEquals(0,m.return20s());
        assertEquals(10200,m.vwap()); assertTrue(m.referenceVwap()<10003);
        assertTrue(score(Strategy.VWAP_FADE,m,0,10200)<-.5);
        assertTrue(score(Strategy.SLOW_MOMENTUM,m,0,10200)>score(Strategy.SLOW_MOMENTUM,history(0),0,10000));
    }
    @Test void silencePromotesOnlyFundedIntentsAndMarketReplaceDoesNotDependOnUnusedLimitPrice() {
        var selector=new BotOpportunitySelector();
        assertEquals("quiet",selector.select("bot",List.of(
                new BotOpportunitySelector.Opportunity("active",2,true,0),
                new BotOpportunitySelector.Opportunity("quiet",1.1,true,90000),
                new BotOpportunitySelector.Opportunity("no_signal",100,false,900000))));
        var p=profile(Strategy.SCALPER);
        assertTrue(new BotOrderPolicy().shouldReplace(p,new BotOrderPolicy.RestingOrder(1,"BUY",9900,99099,0),
                new BotStrategyEngine.Decision("BUY",1,.7,1,true,9900,8000),5000,10,9900,9910));
    }
    @Test void neutralIntradaySignalsSupplySmallFundedQuotesWithFeesCovered() {
        var engine=new BotStrategyEngine(48);
        var m=PriceMetricService.calculate(List.of(),10000,9950,10050,100,100,0);
        int buys=0,sells=0;
        for(Strategy strategy:List.of(Strategy.SCALPER,Strategy.VWAP_SCALPER,Strategy.MICRO_TREND,Strategy.BOOK_IMBALANCE)) {
            var p=profile(strategy);
            for(int i=0;i<30;i++) {
                var buy=engine.decide(p,m,neutral,new BotStrategyEngine.Position(0,1000000,0,0),10000,0,10,1);
                if(Math.abs(buy.score())<=engine.threshold(p,m)) {
                    buys++; assertEquals("BUY",buy.side()); assertFalse(buy.market());
                    assertTrue(buy.limitPrice()<m.bestAsk()); assertTrue(buy.limitPrice()<10000/1.001);
                    assertTrue(buy.quantity()>=5 && buy.quantity()<=10);
                }
                var sell=engine.decide(p,m,neutral,new BotStrategyEngine.Position(1,1000000,10000,0),10000,0,10,1);
                if(Math.abs(sell.score())<=engine.threshold(p,m)) {
                    sells++; assertEquals("SELL",sell.side()); assertFalse(sell.market());
                    assertTrue(sell.limitPrice()>m.bestBid()); assertTrue(sell.limitPrice()>=10025);
                    assertEquals(1,sell.quantity());
                }
                var broke=engine.decide(p,m,neutral,new BotStrategyEngine.Position(0,0,0,0),10000,0,10,1);
                assertEquals(0,broke.quantity());
            }
        }
        assertTrue(buys>50);assertTrue(sells>50);
    }
    @Test void intradayDirectionAloneDoesNotJustifyPayingAnUneconomicSpread() {
        var engine=new BotStrategyEngine(9);var p=profile(Strategy.BOOK_IMBALANCE);
        var m=PriceMetricService.calculate(List.of(),10000,9950,10050,900,100,0);
        assertTrue(engine.executableEdge(p,m,"BUY",10000)<0);
        for(int i=0;i<30;i++) {
            var buy=engine.decide(p,m,neutral,new BotStrategyEngine.Position(0,1000000,0,0),10000,0,10,1);
            assertEquals("BUY",buy.side()); assertFalse(buy.market());
            assertTrue(buy.limitPrice()<m.bestAsk()); assertTrue(buy.quantity()>=5 && buy.quantity()<=10);
        }
        // A real risk exit can still take liquidity; providing quotes must not disable stop losses.
        var sell=engine.decide(p,m,neutral,new BotStrategyEngine.Position(20,1000000,12000,0),10000,0,10,1);
        assertEquals("SELL",sell.side());assertEquals(m.bestBid(),sell.limitPrice());
    }
    @Test void staleResearchCannotMakeDirectionalCashOnlyBotsPileUpAtTheUpperSafetyWall() {
        var engine=new BotStrategyEngine(91);
        var upper=PriceMetricService.calculate(List.of(),12000,11990,12000,1000,0,0);
        var lower=PriceMetricService.calculate(List.of(),8000,8000,8010,0,1000,0);
        int floorBuyers=0;
        for(var p:BotProfile.defaults(91)) {
            if(BotStrategyEngine.hasInventoryDemand(p))continue;
            var chase=engine.decide(p,upper,neutral,new BotStrategyEngine.Position(0,1_000_000,0,0),20000,0,10,1,"ES",10000);
            assertFalse(chase.side().equals("BUY")&&chase.quantity()>0,"Do not turn all valuations into a hard-wall buy: "+p.strategy());
            var bid=engine.decide(p,lower,neutral,new BotStrategyEngine.Position(0,1_000_000,0,0),5000,0,10,1,"ES",10000);
            if(bid.side().equals("BUY")&&bid.quantity()>=5)floorBuyers++;
        }
        assertTrue(floorBuyers>10,"The symmetric lower edge must attract funded interest");
    }

    @Test void minimumBuyLotsRequireRealCashWhileSellRemaindersCanStillExit() {
        var engine=new BotStrategyEngine(19);var p=profile(Strategy.SCALPER);
        var m=PriceMetricService.calculate(List.of(),10000,9950,10050,100,100,0);
        var funded=engine.decide(p,m,neutral,new BotStrategyEngine.Position(0,1_000_000,0,0),10000,0,10,1);
        assertEquals("BUY",funded.side());assertTrue(funded.quantity()>=5 && funded.quantity()<=10);
        var insufficient=engine.decide(p,m,neutral,new BotStrategyEngine.Position(0,40_000,0,0),10000,0,10,1);
        assertEquals(0,insufficient.quantity(),"No undersized or unfunded new buy to reach the minimum lot");
        var remainder=engine.decide(p,m,neutral,new BotStrategyEngine.Position(3,1_000_000,10000,0),10000,0,10,1);
        assertEquals("SELL",remainder.side());assertEquals(3,remainder.quantity(),"Existing small remainders must not become stranded");
    }

    @Test void thinningAskRecoveryDoesNotCapAnExistingRiskExitToOnlyExcessInventory() {
        var p=profile(Strategy.BOOK_IMBALANCE);
        var m=PriceMetricService.calculate(List.of(),10000,9900,10010,100,1,0);
        var position=new BotStrategyEngine.Position(4,1_000_000,12000,p.holdingTimePreference()+1,3);
        var decision=new BotStrategyEngine(9).decide(p,m,neutral,position,10000,0,10,100);
        assertEquals("SELL",decision.side());
        assertEquals(4,decision.quantity(),"A genuine stop-loss remains eligible for the whole holding");
        assertEquals(m.bestBid(),decision.limitPrice(),"The recovery offer floor must not block a risk exit");
    }

    @Test void lpBacksCompetitiveExternalQuotesButIgnoresRemoteQuotes() {
        var maker=new MarketMakerEngine(); var m=history(0);
        var risk=new MarketMakerEngine.RiskBook(5000000,400,400,1200,12000000);
        var alone=maker.quotes(m,neutral,risk,10,1,new MarketMakerEngine.QuoteConstraints(8000,12000,0,0));
        double bid=alone.stream().filter(q->q.side().equals("BUY")).mapToDouble(MarketMakerEngine.Quote::price).max().orElseThrow();
        double ask=alone.stream().filter(q->q.side().equals("SELL")).mapToDouble(MarketMakerEngine.Quote::price).min().orElseThrow();
        var backed=maker.quotes(m,neutral,risk,10,1,new MarketMakerEngine.QuoteConstraints(8000,12000,(long)bid,(long)ask));
        assertEquals(8,backed.size());
        assertTrue(backed.stream().filter(q->q.side().equals("BUY")).allMatch(q->q.price()<bid));
        assertTrue(backed.stream().filter(q->q.side().equals("SELL")).allMatch(q->q.price()>ask));
        var remote=maker.quotes(m,neutral,risk,10,1,new MarketMakerEngine.QuoteConstraints(8000,12000,8500,11500));
        assertEquals(alone,remote,"Remote orders must not widen the LP spread");
    }
    @Test void cashBackedFlowDemandWorksWithFlatHistoryAndFallsAsInventoryAccumulates() {
        var engine=new BotStrategyEngine(31); var identical=new BotStrategyEngine(31);
        var p=profile(Strategy.NOISE_RANDOM); var m=history(0);
        assertEquals(0,engine.targetQuantity(p,"ES",0,0,15,10000));
        assertTrue(engine.targetQuantity(profile(Strategy.FAST_MOMENTUM),"ES",0,1000000,15,10000)>0,
                "Trend traders also need a funded holding target rather than a permanent zero-inventory target");
        double budget=0;
        for(int i=0;i<15;i++) {
            double target=engine.targetQuantity(p,"S"+i,1000000,1000000,15,10000);
            assertEquals(target,identical.targetQuantity(p,"S"+i,1000000,1000000,15,10000));
            budget+=target*10000;
            double empty=engine.score(p,m,neutral,new BotStrategyEngine.Position(0,1000000,0,0,target),10000,0,0);
            double full=engine.score(p,m,neutral,new BotStrategyEngine.Position((int)Math.ceil(target)+2,1000000,0,0,target),10000,0,0);
            assertTrue(empty>p.confidenceThreshold()); assertTrue(full<empty);
        }
        assertTrue(budget<750000);
        assertNotEquals(engine.targetQuantity(p,"ES",0,1000000,15,10000),engine.targetQuantity(p,"ES",60000,1000000,15,10000));
    }

    @Test void deepDrawdownCreatesCashBackedDipBuyersAndDoesNotPanicSellFreshInventory() {
        var engine=new BotStrategyEngine(91);
        var m=PriceMetricService.calculate(List.of(),8000,7990,8010,0,100,0);
        int buys=0,actionableSells=0,heldSells=0,capitulationSells=0;
        for(BotProfile p:BotProfile.defaults(91)) {
            var empty=engine.decide(p,m,neutral,new BotStrategyEngine.Position(0,1_000_000,0,0),8000,0,10,1,"ES",10000);
            if(empty.side().equals("BUY") && empty.quantity()>0) buys++;
            if(empty.side().equals("SELL") && empty.quantity()>0) actionableSells++;
            var held=engine.decide(p,m,neutral,new BotStrategyEngine.Position(1,1_000_000,8000,0),8000,0,10,1,"ES",10000);
            if(held.side().equals("SELL") && held.quantity()>0) heldSells++;
            var stopped=engine.decide(p,m,neutral,new BotStrategyEngine.Position(1,1_000_000,9500,0),8000,0,10,1,"ES",10000);
            if(stopped.side().equals("SELL") && stopped.quantity()>0) capitulationSells++;
        }
        assertTrue(buys>6,"deep drawdown should create a material buy side");
        assertEquals(0,actionableSells,"cash-only bots must not create naked sells");
        assertEquals(0,heldSells,"fresh inventory should not be panic-sold without a risk exit");
        assertEquals(0,capitulationSells,"a stop-loss must not stack a sell into an empty bid book at a deep floor");
    }

    @Test void swingCanSeeAMultiMinuteTrendAfterShortTermReturnsGoFlat() {
        var trades=List.of(new PriceMetricService.Trade(0,10000,10),new PriceMetricService.Trade(240000,10200,10),
                new PriceMetricService.Trade(300000,10200,10));
        var m=PriceMetricService.calculate(trades,10200,10190,10210,100,100,300000);
        assertEquals(0,m.return20s()); assertTrue(m.return300s()>.019);
        assertTrue(score(Strategy.SWING_TREND,m,0,10200)>.5);
    }
    @Test void seedReproducesProfilesPatternsAndRegimes() {
        assertEquals(BotProfile.defaults(123),BotProfile.defaults(123));
        assertNotEquals(BotProfile.defaults(123),BotProfile.defaults(456));
        PatternEngine a=new PatternEngine(123),b=new PatternEngine(123);
        MarketRegimeEngine ra=new MarketRegimeEngine(123),rb=new MarketRegimeEngine(123);
        for(long time=0;time<1000000;time+=10000) {
            assertEquals(a.environment("A",time),b.environment("A",time));
            ra.advance(time,Map.of("A","RPG","B","RPG")); rb.advance(time,Map.of("A","RPG","B","RPG"));
            assertEquals(ra.environment("A","RPG"),rb.environment("A","RPG"));
        }
    }
    @Test void patternsHaveCooldownAndNaturalTransitions() {
        var engine=new PatternEngine(1);
        assertEquals(50,PatternEngine.Pattern.values().length);
        var from=PatternEngine.Pattern.STRONG_UPTREND;
        var to=PatternEngine.Pattern.BULL_PULLBACK;
        assertTrue(engine.transitionWeight(from,to,List.of())>engine.transitionWeight(from,PatternEngine.Pattern.GAP_DOWN_FADE,List.of()));
        assertTrue(engine.transitionWeight(from,to,List.of(to))<engine.transitionWeight(from,to,List.of()));
        engine.environment("A",0); var first=engine.current("A");
        engine.environment("A",49000); assertEquals(first,engine.current("A"));
    }
    @Test void regimePersistsAndSectorShockIsShared() {
        var engine=new MarketRegimeEngine(1);
        engine.advance(0,Map.of("A","RPG","B","RPG")); var first=engine.regime();
        engine.advance(119000,Map.of("A","RPG","B","RPG")); assertEquals(first,engine.regime());
        // Unknown symbols have no individual shock, exposing exactly the shared sector factor.
        assertEquals(engine.environment("X","RPG"),engine.environment("Y","RPG"));
    }
    @Test void lpSkewsInventoryAndWidensSpreadWithVolatility() {
        var engine=new MarketMakerEngine(); var m=history(0);
        var normal=new MarketMakerEngine.RiskBook(5000000,400,400,1200,12000000);
        var overstocked=new MarketMakerEngine.RiskBook(5000000,700,400,1200,12000000);
        assertTrue(engine.reservationPrice(m,overstocked,10)<engine.reservationPrice(m,normal,10));
        var volatileEnv=new MarketEnvironment(0,0,3,1,1,1,.5,0,0,0,1,2);
        assertTrue(engine.halfSpread(m,volatileEnv,normal,10)>engine.halfSpread(m,neutral,normal,10));
        var constraints=new MarketMakerEngine.QuoteConstraints(8000,12000,0,0);
        var quotes=engine.quotes(m,neutral,normal,10,1,constraints);
        assertEquals(4,quotes.stream().filter(q->q.side().equals("BUY")).count());
        assertEquals(4,quotes.stream().filter(q->q.side().equals("SELL")).count());
        assertTrue(engine.quotes(m,neutral,new MarketMakerEngine.RiskBook(0,0,400,1200,12000000),10,1,constraints).isEmpty());
    }
    @Test void thinBooksRefillWithEnoughSharesForALargerBotLotAndHumanReserve() {
        var engine=new MarketMakerEngine();
        var empty=PriceMetricService.calculate(List.of(),10000,10000,10000,0,0,0);
        var risk=new MarketMakerEngine.RiskBook(5000000,100,100,1200,12000000);
        var quotes=engine.quotes(empty,neutral,risk,10,1,
                new MarketMakerEngine.QuoteConstraints(8000,12000,0,0));
        assertEquals(8,quotes.size());
        assertTrue(quotes.stream().allMatch(q->q.quantity()==12));
    }
    @Test void oldJumpsAndTradeCountTruncationDoNotInflateCurrentVolatility() {
        var sparse=List.of(new PriceMetricService.Trade(0,8000,10),
                new PriceMetricService.Trade(10000,10000,10),new PriceMetricService.Trade(590000,10000,10));
        var metrics=PriceMetricService.calculate(sparse,10000,9990,10010,20,20,600000);
        assertEquals(0,metrics.volatility()); assertEquals(50,metrics.rsi());
        List<PriceMetricService.Trade> dense=new ArrayList<>();
        for(int i=0;i<180;i++) dense.add(new PriceMetricService.Trade(i*1000L,i<100?10000:11000,1));
        assertEquals(0,PriceMetricService.calculate(dense,11000,10990,11010,20,20,179000).volatility());
    }
    @Test void lpKeepsDistinctPassiveLevelsAtBothBandEdgesWithoutCreatingResources() {
        var engine=new MarketMakerEngine();
        var volatileEnv=new MarketEnvironment(0,0,5,1,1,2,.3,0,0,0,2,5);
        for(long last:List.of(8000L,8010L,11990L,12000L,19990L,20000L)) {
            long lower=last<15000?8000:16000,upper=last<15000?12000:24000;
            List<PriceMetricService.Trade> trades=new ArrayList<>();
            for(int i=0;i<60;i++) trades.add(new PriceMetricService.Trade(i*1000L,last*(i%2==0?.99:1),10));
            var metrics=PriceMetricService.calculate(trades,last,last-10,last+10,20,20,59000);
            var risk=new MarketMakerEngine.RiskBook(3333333,400,400,1200,24000000);
            var quotes=engine.quotes(metrics,volatileEnv,risk,PriceLimitPolicy.tickSize(last),1,
                    new MarketMakerEngine.QuoteConstraints(lower,upper,0,0));
            assertEquals(8,quotes.size(),"last="+last);
            assertEquals(8,quotes.stream().map(q->q.side()+q.price()).distinct().count());
            for(var q:quotes) {
                assertTrue(q.price()>=lower && q.price()<=upper);
                assertEquals(0,(long)q.price()%PriceLimitPolicy.tickSize((long)q.price()));
            }
            double bid=quotes.stream().filter(q->q.side().equals("BUY")).mapToDouble(MarketMakerEngine.Quote::price).max().orElseThrow();
            double ask=quotes.stream().filter(q->q.side().equals("SELL")).mapToDouble(MarketMakerEngine.Quote::price).min().orElseThrow();
            assertTrue(bid<ask);
            assertTrue((ask-bid)/last<.012,"spread must not approach a VI-sized gap");
            assertTrue(quotes.stream().filter(q->q.side().equals("BUY")).mapToDouble(q->Math.ceil(q.price()*q.quantity()*1.001)).sum()<=risk.cashBudget());
            assertTrue(quotes.stream().filter(q->q.side().equals("SELL")).mapToInt(MarketMakerEngine.Quote::quantity).sum()<=risk.inventory());
        }
    }
    @Test void lpNeverCrossesExternalQuotesEvenWhenOneSideCannotFitLegally() {
        var engine=new MarketMakerEngine(); var metrics=history(0);
        var risk=new MarketMakerEngine.RiskBook(5000000,400,400,1200,12000000);
        var quotes=engine.quotes(metrics,neutral,risk,10,1,new MarketMakerEngine.QuoteConstraints(8000,12000,12000,12010));
        assertTrue(quotes.stream().noneMatch(q->q.side().equals("SELL")));
        assertTrue(quotes.stream().allMatch(q->q.price()<12010 && q.price()<=12000));
    }
    @Test void ownBookCannotWalkReservationPriceAwayFromUnchangedTrades() {
        var engine=new MarketMakerEngine(); var risk=new MarketMakerEngine.RiskBook(5000000,400,400,1200,12000000);
        var metrics=PriceMetricService.calculate(List.of(new PriceMetricService.Trade(0,10000,20)),10000,11990,12010,20,20,1000);
        assertTrue(Math.abs(engine.reservationPrice(metrics,risk,10)-10000)<25);
    }
    @Test void lpAnchorUsesFundamentalAfterAOneSidedLowPrint() {
        var engine=new MarketMakerEngine();
        var trades=List.of(new PriceMetricService.Trade(0,10000,100),new PriceMetricService.Trade(59000,6500,10));
        var metrics=PriceMetricService.calculate(trades,6500,6490,6510,10,10,60000);
        var risk=new MarketMakerEngine.RiskBook(5000000,100,100,1200,12000000);
        assertTrue(engine.fairValue(metrics,10000)>metrics.lastPrice());
        assertTrue(engine.fairValue(metrics,10000)<=metrics.lastPrice()*1.005);
        assertTrue(engine.reservationPrice(metrics,risk,10,10000)>metrics.lastPrice());
    }
    @Test void lpUsesLastExecutionWhenBookHasDepthButNoRecentTrades() {
        var engine=new MarketMakerEngine();
        var metrics=PriceMetricService.calculate(List.of(),7710,8360,8420,171,49,60000);
        var risk=new MarketMakerEngine.RiskBook(5000000,400,400,1200,12000000);
        var quotes=engine.quotes(metrics,neutral,risk,10,1,
                new MarketMakerEngine.QuoteConstraints(6000,10000,0,0),8400);
        assertEquals(7710,engine.fairValue(metrics,8400));
        var stabilized=BotActivityEngine.stabilizeQuietBook(metrics);
        assertEquals(7710,stabilized.midPrice());
        assertEquals(7710,stabilized.vwap());
        assertTrue(quotes.stream().allMatch(q->Math.abs(q.price()-7710)<=100),
                () -> "quotes detached from last execution: "+quotes);
    }
    @Test void quietBookPreservesNearbyExecutableQuotesInsteadOfInventingAnInsideSpread() {
        var quiet=PriceMetricService.calculate(List.of(),10000,9980,10020,50,50,1000);
        var stabilized=BotActivityEngine.stabilizeQuietBook(quiet);
        assertEquals(9980,stabilized.bestBid());assertEquals(10020,stabilized.bestAsk());
        assertEquals(10000,stabilized.markPrice());
        var atDailyFloor=BotActivityEngine.stabilizeQuietBook(PriceMetricService.calculate(List.of(),2000,2015,2025,30,30,1000));
        assertEquals(2025,atDailyFloor.bestAsk(),"buyers must be able to lift the real offer after a limit-down period");
        assertEquals(2000,atDailyFloor.markPrice());
    }

    @Test void metricsResistTinyLastPrintAndHaveNeutralWarmup() {
        var trades=List.of(new PriceMetricService.Trade(0,10000,1000),new PriceMetricService.Trade(1000,11000,1));
        var m=PriceMetricService.calculate(trades,10000,9990,10010,100,100,1000);
        assertEquals(11000,m.lastPrice()); assertTrue(m.markPrice()<10020);
        var empty=PriceMetricService.calculate(List.of(),10000,9000,12000,0,0,0);
        assertEquals(10000,empty.markPrice()); assertEquals(0,empty.return5s()); assertEquals(50,empty.rsi());
    }
    @Test void profilesLimitResourcesAndDiversifyOrders() {
        var engine=new BotStrategyEngine(42); var m=history(10); Set<Double> prices=new HashSet<>();
        for(BotProfile p:BotProfile.defaults(42)) {
            for(int i=0;i<20;i++) {
                var d=engine.decide(p,m,neutral,new BotStrategyEngine.Position(0,30000,0,0),12000,.04,10,1);
                assertTrue(d.quantity()<=p.maxOrderSize());
                if(d.side().equals("SELL")) assertEquals(0,d.quantity());
                if(d.side().equals("BUY")) assertTrue(d.quantity()<=3);
                prices.add(d.limitPrice()); assertTrue(d.ttlMillis()>0);
            }
        }
        assertTrue(prices.size()>3);
    }
}
