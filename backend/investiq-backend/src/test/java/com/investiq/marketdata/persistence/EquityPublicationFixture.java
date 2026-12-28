package com.investiq.marketdata.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;

public final class EquityPublicationFixture {
    private EquityPublicationFixture() { }

    public static Row standardRow(String hash) {
        return new Row(
            "XNSE|ISIN:INE000SYN0001",
            "SYNTHETIC",
            "NSE",
            "XNSE",
            hash,
            90,
            "BUY",
            "SHORT + LONG",
            true,
            "100.00",
            "1.25",
            "4.50",
            "8.50",
            8,
            55.0,
            1.8,
            18
        );
    }

    public static ObjectNode publicationRow(ObjectMapper mapper, Row fixture) {
        ObjectNode row = mapper.createObjectNode();
        row.put("instrument_key", fixture.instrumentKey());
        row.put("mic", fixture.mic());
        row.put("ticker", fixture.ticker());
        row.put("exchange", fixture.exchange());

        ObjectNode payload = mapper.createObjectNode();
        payload.put("gate_why_reason", "Synthetic fixture passed validation.");
        payload.put("fund_grade_label", "A");
        payload.put("history_bars", 220);
        payload.put("fixture_detail", fixture.hash());
        payload.putObject("market_regime").put("regime", "bull");

        ObjectNode decision = mapper.createObjectNode();
        decision.put("calculation_version", "jev-stage2-v1");
        decision.put("configuration_hash", "fixture-config");
        decision.put("input_hash", "fixture-input-" + fixture.hash());
        decision.put("ticker", fixture.ticker());
        decision.put("exchange", fixture.exchange());
        decision.put("score", fixture.score());
        decision.put("verdict", fixture.verdict());
        decision.put("horizon", fixture.horizon());
        decision.put("stage2_passed", fixture.stage2Passed());
        decision.put("last_price_decimal", fixture.lastPrice());
        decision.set("row_payload", payload);
        decision.set("legacy_source_row", mapper.createObjectNode());
        decision.put("content_hash", "decision-" + fixture.hash());
        decision.put("source_updated_at", "2026-01-01T00:00:00Z");
        row.set("decision", decision);

        ObjectNode indicators = mapper.createObjectNode();
        indicators.put("rsi_14", fixture.rsi());
        indicators.put("rvol_20", fixture.relativeVolume());
        ObjectNode summary = mapper.createObjectNode();
        summary.put("calculation_version", "jev-stage2-v1");
        summary.put("configuration_hash", "fixture-config");
        summary.put("sector", "Technology");
        summary.set("indicators", indicators);
        summary.set("input_hashes", mapper.createObjectNode()
            .put("market_regime", marketRegimeHash()));
        summary.put("calculated_at", "2026-01-01T00:00:00Z");
        summary.put("score", fixture.score());
        summary.put("verdict", fixture.verdict());
        summary.put("horizon", fixture.horizon());
        summary.put("stage2_passed", fixture.stage2Passed());
        summary.put("last_price_decimal", fixture.lastPrice());
        summary.put("change_pct_decimal", fixture.changePct());
        summary.put("return_1m_pct_decimal", fixture.return1m());
        summary.put("return_3m_pct_decimal", fixture.return3m());
        summary.put("piotroski_f", fixture.piotroski());
        summary.put("positive_checks", fixture.positiveChecks());
        summary.put("volume_decimal", "12000");
        summary.put("altman_z", "2.50");
        summary.put("is_fno", false);
        summary.put("is_locked", false);
        summary.put("content_hash", "summary-" + fixture.hash());
        summary.put("source_updated_at", "2026-01-01T00:00:00Z");
        row.set("summary", summary);
        return row;
    }

    public static ArrayNode executeSql(
        ObjectMapper mapper,
        Connection connection,
        String sql,
        List<Object> args
    ) {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < args.size(); index++) {
                statement.setObject(index + 1, args.get(index));
            }
            if (!statement.execute()) {
                return mapper.createArrayNode();
            }
            ArrayNode rows = mapper.createArrayNode();
            try (ResultSet results = statement.getResultSet()) {
                ResultSetMetaData metadata = results.getMetaData();
                while (results.next()) {
                    ObjectNode row = mapper.createObjectNode();
                    for (int column = 1; column <= metadata.getColumnCount(); column++) {
                        Object value = results.getObject(column);
                        String name = metadata.getColumnLabel(column);
                        if (value == null) {
                            row.putNull(name);
                        } else {
                            row.set(name, mapper.valueToTree(value));
                        }
                    }
                    rows.add(row);
                }
            }
            return rows;
        } catch (SQLException exception) {
            throw new IllegalStateException("Synthetic SQLite publication SQL failed.", exception);
        }
    }

    public static String marketRegimeHash() {
        return sha256("{\"regime\":\"bull\"}");
    }

    public static String snapshotVersion(
        ObjectMapper mapper,
        String catalogVersion,
        String catalogSourceVersion,
        String historyVersion,
        String quoteVersion,
        String fundamentalsVersion,
        String marketRegimeHash
    ) {
        ArrayNode inputs = mapper.createArrayNode()
            .add(catalogVersion)
            .add(catalogSourceVersion)
            .add(historyVersion)
            .add(quoteVersion)
            .add(fundamentalsVersion)
            .add(marketRegimeHash);
        return sha256(inputs.toString());
    }

    public static String snapshotHash(List<Row> rows, String snapshotVersion) {
        List<Row> sorted = rows.stream()
            .sorted(java.util.Comparator.comparing(Row::instrumentKey))
            .toList();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Row row : sorted) {
                digest.update(row.instrumentKey().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(("decision-" + row.hash()).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(("summary-" + row.hash()).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            }
            digest.update(snapshotVersion.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    public record Row(
        String instrumentKey,
        String ticker,
        String exchange,
        String mic,
        String hash,
        int score,
        String verdict,
        String horizon,
        boolean stage2Passed,
        String lastPrice,
        String changePct,
        String return1m,
        String return3m,
        int piotroski,
        double rsi,
        double relativeVolume,
        int positiveChecks
    ) { }
}
