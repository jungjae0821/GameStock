package com.syuen.backend.market;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PriceLimitPolicyTest {
    @Test void hundredWonListingCanTradeBelowItsOpeningPrice() {
        var daily=PriceLimitPolicy.dailyBand("KD",100);
        var bots=PriceLimitPolicy.botBand("KD",100);
        assertEquals(70,daily.lowerPrice());
        assertEquals(130,daily.upperPrice());
        assertEquals(80,bots.lowerPrice());
        assertEquals(120,bots.upperPrice());
        assertEquals(99,PriceLimitPolicy.previousTickPrice(100));
        assertEquals(1,PriceLimitPolicy.dailyBand("KD",1).lowerPrice());
        var quote=new MarketModels.Stock("KD","카트라이더: 드리프트","레이싱",72,-10,1);
        assertEquals(80,quote.referencePrice());
        assertEquals(56,quote.limitDown());
    }

    @Test void everyStockUsesTheSameThirtyPercentDailyBand() {
        for(String code:java.util.List.of("AK","VR","KRP","PW","CRK","ES","TR")) {
            var daily=PriceLimitPolicy.dailyBand(code,10000);
            var bots=PriceLimitPolicy.botBand(code,10000);
            assertEquals(7000,daily.lowerPrice());
            assertEquals(13000,daily.upperPrice());
            assertEquals(8000,bots.lowerPrice());
            assertEquals(12000,bots.upperPrice());
            assertEquals(Double.POSITIVE_INFINITY,PriceLimitPolicy.staticViRate(code));
        }
        assertEquals(7000,PriceLimitPolicy.dailyBand("GI",10000).lowerPrice());
        assertEquals(13000,PriceLimitPolicy.dailyBand("GI",10000).upperPrice());
        assertEquals(12000,PriceLimitPolicy.quoteBand("GI",10000,0).upperPrice());
        assertEquals(12000,PriceLimitPolicy.quoteBand("GI",10000,.1).upperPrice());
        assertTrue(PriceLimitPolicy.quoteBand("BA",14790,0).contains(16000),
                "A funded seller inside the bot band must not be discarded by a hidden 6% cap");
    }

    @Test
    void dailyBandMatchesKrxThirtyPercentExample() {
        PriceLimitPolicy.PriceBand band = PriceLimitPolicy.dailyBand(9_940L);

        assertEquals(6_960L, band.lowerPrice());
        assertEquals(12_920L, band.upperPrice());
    }

    @Test
    void botBandAlwaysStaysInsideDailyLimit() {
        PriceLimitPolicy.PriceBand daily = PriceLimitPolicy.dailyBand(12_450L);
        PriceLimitPolicy.PriceBand bot = PriceLimitPolicy.botBand(12_450L);

        assertTrue(bot.lowerPrice() > daily.lowerPrice());
        assertTrue(bot.upperPrice() < daily.upperPrice());
        assertEquals(bot.upperPrice(), bot.clamp(daily.upperPrice()));
        assertEquals(bot.lowerPrice(), bot.clamp(daily.lowerPrice()));
    }

    @Test
    void boundariesUseValidTickPrices() {
        PriceLimitPolicy.PriceBand band = PriceLimitPolicy.dailyBand(21_430L);

        assertEquals(0, band.lowerPrice() % PriceLimitPolicy.tickSize(band.lowerPrice()));
        assertEquals(0, band.upperPrice() % PriceLimitPolicy.tickSize(band.upperPrice()));
        assertTrue(band.contains(band.lowerPrice()));
        assertTrue(band.contains(band.upperPrice()));
    }

    @Test
    void tickSizeMatchesKrxStockPriceBands() {
        assertEquals(1L, PriceLimitPolicy.tickSize(1_999L));
        assertEquals(5L, PriceLimitPolicy.tickSize(2_000L));
        assertEquals(5L, PriceLimitPolicy.tickSize(4_999L));
        assertEquals(10L, PriceLimitPolicy.tickSize(5_000L));
        assertEquals(10L, PriceLimitPolicy.tickSize(19_999L));
        assertEquals(50L, PriceLimitPolicy.tickSize(20_000L));
        assertEquals(100L, PriceLimitPolicy.tickSize(50_000L));
        assertEquals(500L, PriceLimitPolicy.tickSize(200_000L));
        assertEquals(1_000L, PriceLimitPolicy.tickSize(500_000L));
    }

    @Test
    void nextAndPreviousTicksCrossKrxBoundaries() {
        assertEquals(2_000L, PriceLimitPolicy.nextTickPrice(1_999L));
        assertEquals(2_005L, PriceLimitPolicy.nextTickPrice(2_000L));
        assertEquals(1_999L, PriceLimitPolicy.previousTickPrice(2_000L));
        assertEquals(4_995L, PriceLimitPolicy.previousTickPrice(5_000L));
    }
}
