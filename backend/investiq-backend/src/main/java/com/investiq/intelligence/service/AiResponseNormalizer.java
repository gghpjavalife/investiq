package com.investiq.intelligence.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.intelligence.dto.AiNormalizationResult;
import com.investiq.intelligence.dto.AnalysisAssessment;
import com.investiq.intelligence.dto.IntelligenceAnalysis;
import com.investiq.intelligence.dto.TradeTarget;
import com.investiq.intelligence.exception.AiResponseException;
import com.investiq.risk.service.RiskAssessmentService;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class AiResponseNormalizer {
    private static final Set<String> PORTFOLIO_THESIS_FIELDS = Set.of(
        "portfolio_health_summary",
        "top3_concentration_pct",
        "sector_exposure",
        "cash_deployment_guidance",
        "action_plan"
    );
    private static final Set<String> SECTOR_EXPOSURE_FIELDS = Set.of("sector", "weight_pct");
    private static final Set<String> HOLDING_ACTION_FIELDS = Set.of(
        "symbol", "action", "confidence_pct", "target_price", "trailing_stop", "rationale"
    );
    private static final Set<String> REQUIRED_HOLDING_ACTION_FIELDS = Set.of(
        "symbol", "action", "confidence_pct", "rationale"
    );
    private static final Set<String> TOP_LEVEL_FIELDS = Set.of(
        "analysis", "assessment", "cash_deployment_list"
    );
    private static final Set<String> LEGACY_TOP_LEVEL_FIELDS = Set.of(
        "analysis", "cash_deployment_list"
    );
    private static final Set<String> ASSESSMENT_FIELDS = Set.of(
        "sentiment", "summary", "strengths", "warnings", "suggestions"
    );
    private static final Set<String> ASSESSMENT_FIELDS_WITH_SCENARIOS = Set.of(
        "sentiment", "summary", "strengths", "warnings", "suggestions", "scenarios"
    );
    private static final String MISSING_ASSESSMENT_WARNING =
        "The provider did not return categorized assessment details.";
    private final ObjectMapper objectMapper;
    private final RiskAssessmentService riskAssessmentService;

    public AiResponseNormalizer(
        ObjectMapper objectMapper,
        RiskAssessmentService riskAssessmentService
    ) {
        this.objectMapper = objectMapper;
        this.riskAssessmentService = riskAssessmentService;
    }

    public AiNormalizationResult normalize(
        String content,
        String provider,
        Map<?, ?> livePrices,
        Set<?> allowedCandidates
    ) {
        if (content == null || content.isEmpty()) {
            throw error(provider, "returned an empty analysis response.");
        }

        Object parsed;
        try {
            parsed = objectMapper.readValue(content, new TypeReference<>() { });
        } catch (JsonProcessingException exception) {
            throw new AiResponseException(provider + " returned invalid JSON.", exception);
        }
        if (!(parsed instanceof Map<?, ?> result)) {
            throw error(provider, "returned an invalid portfolio analysis.");
        }

        Object targetsValue = result.get("cash_deployment_list");
        if (!(targetsValue instanceof List<?> rawTargets)) {
            throw error(provider, "response is missing the required JSON fields.");
        }
        Set<String> fields = stringKeys(result);
        if (!fields.equals(LEGACY_TOP_LEVEL_FIELDS) && !fields.equals(TOP_LEVEL_FIELDS)) {
            throw error(provider, "returned unexpected top-level JSON fields.");
        }
        Object analysisValue = result.get("analysis");
        if (!(analysisValue instanceof String analysis)) {
            throw error(provider, "analysis must be a string.");
        }

        AnalysisAssessment assessment = result.containsKey("assessment")
            ? normalizeAssessment(result.get("assessment"), provider)
            : legacyAssessment(analysis);
        Map<String, Double> prices = normalizePrices(livePrices);
        Set<String> candidates = allowedCandidates == null
            ? null
            : normalizeTickers(allowedCandidates);
        List<TradeTarget> normalizedTargets = new ArrayList<>();
        Set<String> seenTickers = new LinkedHashSet<>();
        int rejectedTargets = 0;

        for (Object rawTarget : rawTargets) {
            if (!(rawTarget instanceof Map<?, ?> target)) {
                throw error(provider, "returned a malformed trade target.");
            }
            Object tickerValue = target.containsKey("Ticker")
                ? target.get("Ticker")
                : "";
            String ticker = pythonString(tickerValue).strip()
                .toUpperCase(Locale.ROOT);
            double targetPrice;
            double entryPrice;
            double stopLoss;
            double riskReward;
            double confidence;
            try {
                targetPrice = pythonFloat(target.get("Target_Price"));
                entryPrice = pythonFloat(target.get("Entry_Price"));
                stopLoss = pythonFloat(target.get("Stop_Loss"));
                riskReward = pythonFloat(target.get("Risk_Reward_Ratio"));
                confidence = pythonFloat(target.get("Confidence_Score"));
            } catch (IllegalArgumentException exception) {
                throw new AiResponseException(
                    provider + " returned invalid entry, target, stop, risk/reward, "
                        + "or confidence values.",
                    exception
                );
            }

            if (!prices.containsKey(ticker)
                || candidates != null && !candidates.contains(ticker)
                || seenTickers.contains(ticker)) {
                rejectedTargets++;
                continue;
            }

            Object reasoning = target.get("Reasoning");
            Object entryRationale = target.get("Entry_Rationale");
            Object riskRationale = target.get("Risk_Rationale");
            Object holdingPeriod = target.get("Holding_Period");
            if (!finite(targetPrice, entryPrice, stopLoss, riskReward)
                || stopLoss <= 0
                || entryPrice <= stopLoss
                || targetPrice <= entryPrice
                || riskReward <= 0
                || !Double.isFinite(confidence)
                || confidence < 0
                || confidence > 100
                || !(reasoning instanceof String)
                || !(entryRationale instanceof String)
                || !(riskRationale instanceof String)
                || !(holdingPeriod instanceof String)) {
                throw error(provider, "returned an unsupported or invalid trade target.");
            }

            seenTickers.add(ticker);
            double calculatedRiskReward =
                (targetPrice - entryPrice) / (entryPrice - stopLoss);
            normalizedTargets.add(new TradeTarget(
                ticker,
                prices.get(ticker),
                entryPrice,
                targetPrice,
                stopLoss,
                calculatedRiskReward,
                (String) holdingPeriod,
                (String) entryRationale,
                (String) riskRationale,
                confidence,
                (String) reasoning,
                normalizeSector(target.get("Sector"), ticker)
            ));
        }

        if (rejectedTargets > 0) {
            analysis += "\n\n" + rejectedTargets
                + " recommendation(s) were excluded because they were duplicate or "
                + "lacked a supported authenticated live quote.";
        }
        return new AiNormalizationResult(
            new IntelligenceAnalysis(analysis, assessment, List.copyOf(normalizedTargets)),
            rejectedTargets
        );
    }

    public ObjectNode normalizePortfolioThesis(String content, JsonNode portfolioPayload) {
        Set<String> holdings = portfolioHoldingSymbols(portfolioPayload);
        JsonNode parsed;
        try {
            parsed = objectMapper.readTree(content);
        } catch (JsonProcessingException exception) {
            throw new AiResponseException(
                "Gemini returned invalid portfolio thesis JSON.",
                exception
            );
        }
        if (parsed == null || !parsed.isObject()
            || !PORTFOLIO_THESIS_FIELDS.equals(stringKeys(parsed))) {
            throw new AiResponseException(
                "Gemini returned a portfolio thesis with invalid fields."
            );
        }

        JsonNode summary = parsed.get("portfolio_health_summary");
        JsonNode guidance = parsed.get("cash_deployment_guidance");
        if (!summary.isTextual() || !guidance.isTextual()) {
            throw new AiResponseException(
                "Gemini returned invalid portfolio thesis summaries."
            );
        }

        double concentration = boundedNumber(
            parsed.get("top3_concentration_pct"),
            0,
            100,
            "top-three concentration"
        );
        ArrayNode exposures = normalizeSectorExposure(parsed.get("sector_exposure"));
        ArrayNode actions = normalizeHoldingActions(parsed.get("action_plan"), holdings);
        JsonNode metrics = portfolioPayload.get("portfolio_metrics");
        if (metrics != null && metrics.isObject()) {
            JsonNode suppliedConcentration = metrics.get("top3_concentration_pct");
            if (isFiniteNumber(suppliedConcentration)) {
                concentration = Math.rint(
                    Math.max(0, Math.min(100, suppliedConcentration.doubleValue())) * 100
                ) / 100;
            }
            JsonNode suppliedExposures = metrics.get("sector_exposure");
            if (suppliedExposures != null && suppliedExposures.isArray()) {
                exposures = normalizeSectorExposure(suppliedExposures);
            }
        }

        ObjectNode result = objectMapper.createObjectNode();
        result.put("portfolio_health_summary", summary.textValue());
        result.put("top3_concentration_pct", concentration);
        result.set("sector_exposure", exposures);
        result.put("cash_deployment_guidance", guidance.textValue());
        result.set("action_plan", actions);
        return result;
    }

    private Set<String> portfolioHoldingSymbols(JsonNode portfolioPayload) {
        JsonNode holdings = portfolioPayload == null ? null : portfolioPayload.get("holdings");
        if (holdings == null || !holdings.isArray() || holdings.isEmpty()
            || holdings.size() > 1_000) {
            throw new AiConfigurationValidationException(
                "Portfolio equity holdings must be a non-empty list."
            );
        }
        Set<String> symbols = new LinkedHashSet<>();
        for (JsonNode holding : holdings) {
            JsonNode symbolNode = holding == null ? null : holding.get("symbol");
            if (symbolNode == null || !symbolNode.isTextual()) {
                throw new AiConfigurationValidationException(
                    "Portfolio holdings must have unique, non-empty symbols."
                );
            }
            String symbol = symbolNode.textValue().strip().toUpperCase(Locale.ROOT);
            if (symbol.isEmpty() || symbol.length() > 64 || !symbols.add(symbol)) {
                throw new AiConfigurationValidationException(
                    "Portfolio holdings must have unique, non-empty symbols."
                );
            }
        }
        return symbols;
    }

    private ArrayNode normalizeSectorExposure(JsonNode value) {
        if (value == null || !value.isArray() || value.size() > 100) {
            throw new AiResponseException("Gemini returned invalid sector exposure.");
        }
        ArrayNode result = objectMapper.createArrayNode();
        for (JsonNode sector : value) {
            if (sector == null || !sector.isObject()
                || !SECTOR_EXPOSURE_FIELDS.equals(stringKeys(sector))) {
                throw new AiResponseException("Gemini returned invalid sector exposure.");
            }
            JsonNode name = sector.get("sector");
            if (name == null || !name.isTextual()) {
                throw new AiResponseException("Gemini returned invalid sector exposure.");
            }
            ObjectNode normalized = objectMapper.createObjectNode();
            normalized.put("sector", name.textValue());
            normalized.put(
                "weight_pct",
                boundedNumber(sector.get("weight_pct"), 0, 100, "sector weight")
            );
            result.add(normalized);
        }
        return result;
    }

    private ArrayNode normalizeHoldingActions(JsonNode value, Set<String> holdings) {
        if (value == null || !value.isArray() || value.size() != holdings.size()) {
            throw new AiResponseException(
                "Gemini portfolio thesis did not cover each holding exactly once."
            );
        }
        ArrayNode result = objectMapper.createArrayNode();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode action : value) {
            Set<String> fields = action != null && action.isObject()
                ? stringKeys(action)
                : Set.of();
            if (!HOLDING_ACTION_FIELDS.containsAll(fields)
                || !fields.containsAll(REQUIRED_HOLDING_ACTION_FIELDS)) {
                throw new AiResponseException("Gemini returned an invalid holding action.");
            }
            JsonNode symbolValue = action.get("symbol");
            JsonNode actionValue = action.get("action");
            JsonNode rationale = action.get("rationale");
            if (symbolValue == null || !symbolValue.isTextual()
                || actionValue == null || !actionValue.isTextual()
                || rationale == null || !rationale.isTextual()) {
                throw new AiResponseException("Gemini returned an invalid holding action.");
            }
            String symbol = symbolValue.textValue().strip().toUpperCase(Locale.ROOT);
            String decision = actionValue.textValue();
            if (!holdings.contains(symbol) || !seen.add(symbol)
                || !Set.of("ADD", "HOLD", "TRIM").contains(decision)) {
                throw new AiResponseException(
                    "Gemini portfolio thesis did not cover each holding exactly once."
                );
            }
            double confidence = boundedNumber(
                action.get("confidence_pct"),
                0,
                100,
                "holding confidence"
            );
            ObjectNode normalized = objectMapper.createObjectNode();
            normalized.put("symbol", symbol);
            normalized.put("action", decision);
            normalized.put("confidence_pct", confidence);
            normalized.set(
                "target_price",
                optionalPositiveNumber(action.get("target_price"), "target price")
            );
            normalized.set(
                "trailing_stop",
                optionalPositiveNumber(action.get("trailing_stop"), "trailing stop")
            );
            normalized.put("rationale", rationale.textValue());
            result.add(normalized);
        }
        if (!seen.equals(holdings)) {
            throw new AiResponseException(
                "Gemini portfolio thesis did not cover each holding exactly once."
            );
        }
        return result;
    }

    private JsonNode optionalPositiveNumber(JsonNode value, String label) {
        if (value == null || value.isNull()) {
            return objectMapper.getNodeFactory().nullNode();
        }
        double parsed = boundedNumber(value, 0, Double.MAX_VALUE, label);
        if (parsed <= 0) {
            throw new AiResponseException("Gemini returned an invalid " + label + ".");
        }
        return objectMapper.valueToTree(parsed);
    }

    private double boundedNumber(JsonNode value, double minimum, double maximum, String label) {
        if (!isFiniteNumber(value)) {
            throw new AiResponseException("Gemini returned an invalid " + label + ".");
        }
        double parsed = value.doubleValue();
        if (parsed < minimum || parsed > maximum) {
            throw new AiResponseException("Gemini returned an invalid " + label + ".");
        }
        return parsed;
    }

    private boolean isFiniteNumber(JsonNode value) {
        return value != null && value.isNumber()
            && Double.isFinite(value.doubleValue());
    }

    private Set<String> stringKeys(JsonNode node) {
        Set<String> keys = new LinkedHashSet<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private AnalysisAssessment normalizeAssessment(Object value, String provider) {
        if (!(value instanceof Map<?, ?> assessment)) {
            throw error(provider, "returned an invalid portfolio assessment.");
        }
        Set<String> fields = stringKeys(assessment);
        if (!fields.equals(ASSESSMENT_FIELDS)
            && !fields.equals(ASSESSMENT_FIELDS_WITH_SCENARIOS)) {
            throw error(provider, "returned an invalid portfolio assessment.");
        }
        Object sentimentValue = assessment.get("sentiment");
        if (!(sentimentValue instanceof String sentiment)
            || !Set.of("positive", "cautious", "negative").contains(sentiment)) {
            throw error(provider, "returned an invalid assessment sentiment.");
        }
        Object summaryValue = assessment.get("summary");
        if (!(summaryValue instanceof String summary) || summary.strip().isEmpty()) {
            throw error(provider, "returned an empty assessment summary.");
        }
        return new AnalysisAssessment(
            sentiment,
            summary,
            category(assessment.get("strengths"), "strengths", provider),
            category(assessment.get("warnings"), "warnings", provider),
            category(assessment.get("suggestions"), "suggestions", provider)
        );
    }

    private List<String> category(Object value, String name, String provider) {
        if (!(value instanceof List<?> entries)
            || entries.size() > 5
            || entries.stream().anyMatch(item ->
                !(item instanceof String text) || text.strip().isEmpty())) {
            throw error(provider, "returned invalid assessment " + name + ".");
        }
        return entries.stream().map(String.class::cast).toList();
    }

    private AnalysisAssessment legacyAssessment(String analysis) {
        return new AnalysisAssessment(
            "cautious",
            analysis,
            List.of(),
            List.of(MISSING_ASSESSMENT_WARNING),
            List.of()
        );
    }

    private Map<String, Double> normalizePrices(Map<?, ?> livePrices) {
        if (livePrices == null || livePrices.isEmpty()) {
            return Map.of();
        }
        var normalized = new java.util.LinkedHashMap<String, Double>();
        livePrices.forEach((key, value) -> {
            Double price = finitePythonNumber(value);
            if (price != null && price > 0) {
                normalized.put(pythonString(key).strip().toUpperCase(Locale.ROOT), price);
            }
        });
        return Map.copyOf(normalized);
    }

    private Set<String> normalizeTickers(Set<?> tickers) {
        Set<String> normalized = new LinkedHashSet<>();
        for (Object ticker : tickers) {
            normalized.add(pythonString(ticker).strip().toUpperCase(Locale.ROOT));
        }
        return normalized;
    }

    private String normalizeSector(Object value, String ticker) {
        if (isPythonTruthy(value)) {
            return pythonString(value).strip();
        }
        return riskAssessmentService.sectorForTicker(ticker);
    }

    private Set<String> stringKeys(Map<?, ?> map) {
        Set<String> keys = new LinkedHashSet<>();
        for (Object key : map.keySet()) {
            if (!(key instanceof String text)) {
                return Set.of();
            }
            keys.add(text);
        }
        return keys;
    }

    private String pythonString(Object value) {
        if (value == null) {
            return "None";
        }
        if (value instanceof Boolean bool) {
            return bool ? "True" : "False";
        }
        return value.toString();
    }

    private double pythonFloat(Object value) {
        if (value instanceof Boolean bool) {
            return bool ? 1.0 : 0.0;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            String normalized = text.strip();
            if (normalized.equalsIgnoreCase("nan")
                || normalized.equalsIgnoreCase("+nan")
                || normalized.equalsIgnoreCase("-nan")) {
                return Double.NaN;
            }
            if (normalized.equalsIgnoreCase("inf")
                || normalized.equalsIgnoreCase("+inf")
                || normalized.equalsIgnoreCase("infinity")
                || normalized.equalsIgnoreCase("+infinity")) {
                return Double.POSITIVE_INFINITY;
            }
            if (normalized.equalsIgnoreCase("-inf")
                || normalized.equalsIgnoreCase("-infinity")) {
                return Double.NEGATIVE_INFINITY;
            }
            if (!normalized.matches(
                "[+-]?(?:(?:\\d+(?:\\.\\d*)?)|(?:\\.\\d+))(?:[eE][+-]?\\d+)?"
            )) {
                throw new IllegalArgumentException("Invalid numeric value.");
            }
            try {
                return Double.parseDouble(normalized);
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException(exception);
            }
        }
        throw new IllegalArgumentException("Value cannot be converted to a number.");
    }

    private Double finitePythonNumber(Object value) {
        if (value instanceof Boolean bool) {
            return bool ? 1.0 : 0.0;
        }
        if (value instanceof Number number) {
            double parsed = number.doubleValue();
            return Double.isFinite(parsed) ? parsed : null;
        }
        return null;
    }

    private boolean isPythonTruthy(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof String text) {
            return !text.isEmpty();
        }
        if (value instanceof Number number) {
            return number.doubleValue() != 0;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        return true;
    }

    private boolean finite(double... values) {
        for (double value : values) {
            if (!Double.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    private AiResponseException error(String provider, String message) {
        return new AiResponseException(provider + " " + message);
    }
}
