package com.investiq;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import com.investiq.portfolio.service.TursoResearchProperties;
import com.investiq.marketdata.persistence.LegacyMigrationProperties;

@SpringBootApplication
@EnableConfigurationProperties({
    TursoResearchProperties.class,
    LegacyMigrationProperties.class
})
public class InvestiqBackendApplication {
    public static void main(String[] args) {
        SpringApplication.run(InvestiqBackendApplication.class, args);
    }
}
