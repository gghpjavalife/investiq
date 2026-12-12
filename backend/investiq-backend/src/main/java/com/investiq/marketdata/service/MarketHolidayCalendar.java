package com.investiq.marketdata.service;

import java.time.LocalDate;

public interface MarketHolidayCalendar {
    boolean isHoliday(LocalDate date);

    String source();

    boolean isConfigured();
}
