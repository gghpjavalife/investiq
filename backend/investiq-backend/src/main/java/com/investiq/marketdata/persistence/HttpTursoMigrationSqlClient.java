package com.investiq.marketdata.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import com.investiq.portfolio.repository.HttpTursoResearchRepository;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class HttpTursoMigrationSqlClient implements MigrationSqlClient {
    private final HttpTursoResearchRepository repository;

    public HttpTursoMigrationSqlClient(HttpTursoResearchRepository repository) {
        this.repository = repository;
    }

    @Override
    public JsonNode execute(String sql, List<Object> arguments) {
        return repository.executeMigrationStatement(sql, arguments);
    }
}
