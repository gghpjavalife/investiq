package com.investiq.scheduling.config;

import com.investiq.marketdata.service.MarketExchange;
import com.investiq.marketdata.service.MarketSegment;
import com.investiq.marketdata.service.MarketTradingCalendarService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.TriggerContext;

final class MarketSpecialSessionTrigger implements Trigger {
    private static final Duration CALENDAR_RECHECK_INTERVAL = Duration.ofHours(6);
    private final MarketTradingCalendarService calendar;
    private final Clock clock;
    private final MarketSegment segment;
    private final Duration runInterval;

    MarketSpecialSessionTrigger(
        MarketTradingCalendarService calendar,
        Clock clock,
        MarketSegment segment,
        Duration runInterval
    ) {
        this.calendar = calendar;
        this.clock = clock;
        this.segment = segment;
        this.runInterval = runInterval;
    }

    @Override
    public Instant nextExecution(TriggerContext triggerContext) {
        Instant after = triggerContext.lastActualExecution() == null
            ? clock.instant()
            : triggerContext.lastActualExecution();
        return calendar.nextSpecialSessionRunAfter(
            Set.of(MarketExchange.NSE, MarketExchange.BSE),
            segment,
            after,
            runInterval
        ).orElseGet(() -> clock.instant().plus(CALENDAR_RECHECK_INTERVAL));
    }
}
