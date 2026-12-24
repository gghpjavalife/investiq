package com.investiq.portfolio.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "investiq.research.turso")
public class TursoResearchProperties {
    private String databaseUrl = "";
    private String authToken = "";
    private String analyticsToken = "";
    private Integer readLimit = 100;
    private boolean readOnly;

    public TursoResearchProperties() {
    }

    public TursoResearchProperties(
        String databaseUrl,
        String authToken,
        Integer readLimit
    ) {
        this(databaseUrl, authToken, null, readLimit);
    }

    public TursoResearchProperties(
        String databaseUrl,
        String authToken,
        String analyticsToken,
        Integer readLimit
    ) {
        this.databaseUrl = databaseUrl;
        this.authToken = authToken;
        this.analyticsToken = analyticsToken;
        this.readLimit = readLimit == null ? 100 : readLimit;
    }

    public String databaseUrl() {
        return databaseUrl;
    }

    public String authToken() {
        return authToken;
    }

    public String analyticsToken() {
        return analyticsToken;
    }

    public Integer readLimit() {
        return readLimit;
    }

    public boolean readOnly() {
        return readOnly;
    }

    public void setDatabaseUrl(String databaseUrl) {
        this.databaseUrl = databaseUrl;
    }

    public void setAuthToken(String authToken) {
        this.authToken = authToken;
    }

    public void setAnalyticsToken(String analyticsToken) {
        this.analyticsToken = analyticsToken;
    }

    public void setReadLimit(Integer readLimit) {
        this.readLimit = readLimit;
    }

    public void setReadOnly(boolean readOnly) {
        this.readOnly = readOnly;
    }
}
