package com.investiq.marketdata.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

public interface MigrationSqlClient {
    JsonNode execute(String sql, List<Object> arguments);
}
