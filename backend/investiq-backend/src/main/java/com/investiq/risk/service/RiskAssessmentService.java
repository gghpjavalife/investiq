package com.investiq.risk.service;

import com.investiq.risk.model.ApprovedTrade;
import com.investiq.risk.model.MarketExitAssessment;
import com.investiq.risk.model.RiskAssessment;
import com.investiq.risk.model.RiskCandidate;
import com.investiq.shared.financial.FinancialPrecision;
import com.investiq.shared.exception.QuantityOutOfRangeException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.ZonedDateTime;
import java.time.ZoneId;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class RiskAssessmentService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private final BigDecimal marketExitAtrMultiplier;
    private static final Set<String> ALLOWED_SECTORS =
        Set.of("Energy", "Information Technology", "Financials",
            "Telecommunications", "Consumer Staples",
            "Industrials", "Consumer Discretionary", "Materials", "Utilities");

    private static final Map<String, String> SECTOR_BY_TICKER = Map.ofEntries(
        Map.entry("RELIANCE", "Energy"),
        Map.entry("TCS", "Information Technology"),
        Map.entry("INFY", "Information Technology"),
        Map.entry("HDFCBANK", "Financials"),
        Map.entry("ICICIBANK", "Financials"),
        Map.entry("SBIN", "Financials"),
        Map.entry("BHARTIARTL", "Telecommunications"),
        Map.entry("ITC", "Consumer Staples"),
        Map.entry("KOTAKBANK", "Financials"),
        Map.entry("LT", "Industrials"),
        Map.entry("ETERNAL", "Consumer Discretionary"),
        Map.entry("TATASTEEL", "Materials"),
        Map.entry("IREDA", "Financials"),
        Map.entry("TATAMOTORS", "Consumer Discretionary"),
        Map.entry("PNB", "Financials"),
        Map.entry("ONGC", "Energy"),
        Map.entry("IRFC", "Financials"),
        Map.entry("JIOFIN", "Financials"),
        Map.entry("SUZLON", "Industrials"),
        Map.entry("YESBANK", "Financials"),
        Map.entry("GMRINFRA", "Industrials"),
        Map.entry("ALOKIND", "Consumer Discretionary"),
        Map.entry("JPPOWER", "Utilities")
    );

    public RiskAssessmentService() {
        this(new BigDecimal("3.0"));
    }

    @Autowired
    public RiskAssessmentService(
        @Value("${investiq.risk.market-exit.atr-multiplier:3.0}")
        BigDecimal marketExitAtrMultiplier
    ) {
        if (marketExitAtrMultiplier == null || marketExitAtrMultiplier.signum() <= 0) {
            throw new IllegalArgumentException("The market-exit ATR multiplier must be positive.");
        }
        this.marketExitAtrMultiplier = marketExitAtrMultiplier;
    }

    public MarketExitAssessment assessMarketExit(
        BigDecimal previousHighWater,
        BigDecimal lastTradedPrice,
        BigDecimal dailyAtr
    ) {
        if (lastTradedPrice == null || lastTradedPrice.signum() <= 0) {
            throw new IllegalArgumentException("Last traded price must be positive.");
        }
        if (dailyAtr == null || dailyAtr.signum() <= 0) {
            throw new IllegalArgumentException("Daily ATR must be positive.");
        }
        if (previousHighWater != null && previousHighWater.signum() <= 0) {
            throw new IllegalArgumentException("Previous high-water price must be positive.");
        }

        BigDecimal highWater = previousHighWater == null
            ? lastTradedPrice
            : previousHighWater.max(lastTradedPrice);
        BigDecimal riskBoundary = highWater.subtract(
            marketExitAtrMultiplier.multiply(dailyAtr)
        );
        return new MarketExitAssessment(
            highWater,
            riskBoundary,
            lastTradedPrice.compareTo(riskBoundary) < 0
        );
    }

    public int calculateWholeShareQuantity(
        BigDecimal allocatableCash,
        BigDecimal entryPrice
    ) {
        if (allocatableCash == null
            || entryPrice == null
            || allocatableCash.signum() <= 0
            || entryPrice.signum() <= 0) {
            return 0;
        }

        BigDecimal quantity = allocatableCash.divide(
            entryPrice,
            0,
            RoundingMode.DOWN
        );
        if (quantity.signum() <= 0) {
            return 0;
        }
        try {
            return quantity.intValueExact();
        } catch (ArithmeticException exception) {
            throw new QuantityOutOfRangeException(
                "Calculated whole-share quantity exceeds the supported integer range."
            );
        }
    }

    public String sectorForTicker(String ticker) {
        if (ticker == null) {
            return "Unclassified";
        }
        return SECTOR_BY_TICKER.getOrDefault(
            ticker.trim().toUpperCase(Locale.ROOT),
            "Unclassified"
        );
    }

    public String buyExecutionBlockReason(
        BigDecimal realizedDailyLossPct,
        ZonedDateTime buyLockUntil,
        int activePositions,
        ZonedDateTime now
    ) {
        ZonedDateTime current = atIst(now);
        if (buyLockUntil != null) {
            ZonedDateTime lock = atIst(buyLockUntil);
            if (lock.isAfter(current)) {
                return "New buys are locked until "
                    + lock.truncatedTo(ChronoUnit.MINUTES).toString()
                    + " IST.";
            }
        }
        BigDecimal loss = realizedDailyLossPct == null
            ? BigDecimal.ZERO
            : realizedDailyLossPct;
        if (loss.compareTo(new BigDecimal("-3.0")) <= 0) {
            return "New buys are locked for 24 hours because reported realized daily loss reached -3%.";
        }
        if (current.getDayOfWeek() == DayOfWeek.SATURDAY
            || current.getDayOfWeek() == DayOfWeek.SUNDAY
            || current.toLocalTime().isBefore(LocalTime.of(9, 45))
            || current.toLocalTime().isAfter(LocalTime.of(15, 0))) {
            return "Live buys are allowed only Monday–Friday, 09:45–15:00 IST.";
        }
        if (activePositions >= 8) {
            return "New buys are blocked at the limit of eight active positions.";
        }
        return null;
    }

    public RiskAssessment assess(
        ZonedDateTime now,
        BigDecimal realizedDailyLossPct,
        ZonedDateTime buyLockUntil,
        Integer activePositionsCount,
        BigDecimal cashBalance,
        BigDecimal maxAllocationPct,
        Set<Integer> enabledRules,
        List<String> sectorHoldings,
        List<RiskCandidate> candidates,
        Set<String> allowedTickers
    ) {
        ZonedDateTime current = atIst(now);
        BigDecimal loss = realizedDailyLossPct == null
            ? BigDecimal.ZERO
            : realizedDailyLossPct;
        int positionCount = Math.max(activePositionsCount == null
            ? 0
            : activePositionsCount, 0);
        Set<Integer> enabled = enabledRules == null
            ? Set.of(1, 2, 3, 4, 5, 6)
            : enabledRules;
        List<String> audit = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        audit.add("Starting deterministic forward-chaining evaluation.");

        Map<String, RiskCandidate> validated = validateCandidates(
            candidates,
            allowedTickers,
            audit
        );

        ZonedDateTime lock = buyLockUntil;
        if (enabled.contains(1) && loss.compareTo(new BigDecimal("-3")) <= 0) {
            lock = current.plusHours(24);
            audit.add("Rule 1 (Portfolio circuit breaker): realized daily loss is "
                + loss.setScale(2, RoundingMode.HALF_UP).toPlainString()
                + "%; BUY execution is locked until " + lock.toString() + ".");
            audit.add("Evaluation stopped: the portfolio circuit breaker blocks new buys.");
            return new RiskAssessment(false, "BLOCKED", List.of(), audit,
                List.of("24-hour buy lock"));
        }
        if (enabled.contains(1) && lock != null && atIst(lock).isAfter(current)) {
            audit.add("Rule 1 (Portfolio circuit breaker): existing BUY lock remains active.");
            return new RiskAssessment(false, "BLOCKED", List.of(), audit,
                List.of("Existing buy lock"));
        }
        if (enabled.contains(1)) {
            audit.add("Rule 1 (Portfolio circuit breaker): no active daily-loss lock.");
        }

        boolean tradingOpen = current.getDayOfWeek().getValue() <= 5
            && !current.toLocalTime().isBefore(LocalTime.of(9, 45))
            && !current.toLocalTime().isAfter(LocalTime.of(15, 0));
        if (enabled.contains(2) && !tradingOpen) {
            audit.add("Rule 2 (Trading window): closed; new trades are allowed only Monday–Friday, 09:45–15:00 Asia/Kolkata.");
            return new RiskAssessment(false, "BLOCKED", List.of(), audit,
                List.of("Outside trading window"));
        }

        if (enabled.contains(3) && positionCount >= 8) {
            audit.add("Rule 3 (Position limit): " + positionCount
                + " active positions meet/exceed the limit of 8.");
            return new RiskAssessment(false, "BLOCKED", List.of(), audit,
                List.of("Eight-position focus cap reached"));
        }

        List<RiskCandidate> confidencePassed = validated.values().stream()
            .filter(candidate ->
                !enabled.contains(4)
                    || candidate.confidenceScore().compareTo(new BigDecimal("70")) >= 0)
            .toList();
        audit.add("Rule 4 (Confidence threshold): "
            + confidencePassed.size() + " of " + validated.size()
            + " valid target(s) passed the 70% minimum.");
        if (confidencePassed.isEmpty()) {
            return new RiskAssessment(false, "BLOCKED", List.of(), audit,
                List.of("No high-confidence candidates"));
        }

        BigDecimal cash = cashBalance == null
            ? BigDecimal.ZERO
            : cashBalance.max(BigDecimal.ZERO);
        BigDecimal cap = enabled.contains(5)
            ? (maxAllocationPct == null ? new BigDecimal("100") : maxAllocationPct)
            : new BigDecimal("100");
        if (cap.compareTo(BigDecimal.ZERO) < 0
            || cap.compareTo(new BigDecimal("100")) > 0) {
            audit.add("Rule 5 (Allocation limit): invalid allocation cap.");
            return new RiskAssessment(false, "BLOCKED", List.of(), audit,
                List.of("Invalid allocation cap"));
        }
        BigDecimal allocatable = cash.multiply(cap)
            .divide(
                new BigDecimal("100"),
                FinancialPrecision.FINANCIAL_SCALE,
                FinancialPrecision.FINANCIAL_ROUNDING
            );

        if (cash.compareTo(new BigDecimal("20000")) > 0
            || !enabled.contains(6)) {
            List<ApprovedTrade> approved = new ArrayList<>();
            BigDecimal equalWeight = allocatable.divide(
                BigDecimal.valueOf(confidencePassed.size()),
                FinancialPrecision.FINANCIAL_SCALE,
                FinancialPrecision.FINANCIAL_ROUNDING
            );
            for (RiskCandidate candidate : confidencePassed) {
                int quantity = calculateWholeShareQuantity(
                    equalWeight,
                    candidate.entryPrice()
                );
                if (quantity > 0
                    && candidate.entryPrice().multiply(BigDecimal.valueOf(quantity))
                        .compareTo(allocatable) <= 0) {
                    approved.add(toApproved(candidate, quantity));
                }
            }
            audit.add("Rule 5 (Capital allocation): equal-weight allocation within "
                + cap.setScale(1, RoundingMode.HALF_UP).toPlainString() + "% cap.");
            return new RiskAssessment(
                !approved.isEmpty(),
                approved.isEmpty() ? "BLOCKED" : "APPROVED",
                approved,
                audit,
                approved.isEmpty() ? List.of("No affordable allocation") : warnings
            );
        }

        Set<String> held = new LinkedHashSet<>();
        if (sectorHoldings != null) {
            held.addAll(sectorHoldings);
        }
        List<RiskCandidate> ranked = new ArrayList<>(confidencePassed);
        ranked.sort(Comparator
            .comparing((RiskCandidate candidate) ->
                candidate.sector() != null && !held.contains(candidate.sector()) ? 0 : 1)
            .thenComparing(
                RiskCandidate::confidenceScore,
                Comparator.reverseOrder()
            )
            .thenComparing(RiskCandidate::ticker));

        for (RiskCandidate candidate : ranked) {
            int quantity = calculateWholeShareQuantity(
                allocatable,
                candidate.entryPrice()
            );
            if (quantity > 0) {
                audit.add("Rule 6 approved " + candidate.ticker()
                    + " with quantity " + quantity + ".");
                return new RiskAssessment(
                    true,
                    "APPROVED",
                    List.of(toApproved(candidate, quantity)),
                    audit,
                    warnings
                );
            }
        }
        audit.add("Rule 6 selected no target.");
        return new RiskAssessment(false, "BLOCKED", List.of(), audit,
            List.of("No candidate fits the allocation cap"));
    }

    private Map<String, RiskCandidate> validateCandidates(
        List<RiskCandidate> candidates,
        Set<String> allowedTickers,
        List<String> audit
    ) {
        Map<String, RiskCandidate> byTicker = new LinkedHashMap<>();
        int rejected = 0;
        if (candidates == null) {
            audit.add("Input validation: candidate list was malformed.");
            return byTicker;
        }
        Set<String> allowed = new LinkedHashSet<>(SECTOR_BY_TICKER.keySet());
        if (allowedTickers != null) {
            allowed.addAll(allowedTickers);
        }
        for (RiskCandidate candidate : candidates) {
            if (candidate == null
                || candidate.ticker() == null
                || candidate.entryPrice() == null
                || candidate.entryPrice().signum() <= 0
                || candidate.targetPrice() == null
                || candidate.targetPrice().signum() <= 0
                || candidate.confidenceScore() == null
                || candidate.confidenceScore().compareTo(BigDecimal.ZERO) < 0
                || candidate.confidenceScore().compareTo(new BigDecimal("100")) > 0) {
                rejected++;
                continue;
            }
            String ticker = candidate.ticker().trim().toUpperCase(Locale.ROOT);
            if (!allowed.contains(ticker)) {
                rejected++;
                continue;
            }
            String sector = SECTOR_BY_TICKER.getOrDefault(
                ticker,
                candidate.sector()
            );
            RiskCandidate normalized = new RiskCandidate(
                ticker,
                candidate.entryPrice(),
                candidate.targetPrice(),
                candidate.confidenceScore(),
                sector
            );
            RiskCandidate previous = byTicker.get(ticker);
            if (previous == null
                || normalized.confidenceScore().compareTo(previous.confidenceScore()) > 0) {
                byTicker.put(ticker, normalized);
            }
            if (previous != null) {
                rejected++;
            }
        }
        if (rejected > 0) {
            audit.add("Input validation: rejected " + rejected
                + " malformed, unsupported, or duplicate target(s).");
        }
        return byTicker;
    }

    private ApprovedTrade toApproved(RiskCandidate candidate, int quantity) {
        return new ApprovedTrade(
            candidate.ticker(),
            candidate.entryPrice(),
            candidate.targetPrice(),
            candidate.confidenceScore(),
            candidate.sector(),
            quantity
        );
    }

    private ZonedDateTime atIst(ZonedDateTime value) {
        return value == null
            ? ZonedDateTime.now(IST)
            : value.withZoneSameInstant(IST);
    }
}
