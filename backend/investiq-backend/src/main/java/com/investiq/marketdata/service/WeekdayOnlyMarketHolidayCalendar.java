package com.investiq.marketdata.service;

import java.time.LocalDate;
import org.springframework.stereotype.Component;

@Component
public class WeekdayOnlyMarketHolidayCalendar implements MarketHolidayCalendar {
    @Override
    public boolean isHoliday(LocalDate date) {
        return false;
    }

    @Override
    public String source() {
        return "WEEKDAYS_ONLY";
    }

    @Override
    public boolean isConfigured() {
        return false;
    }
}
