import {
  ApplicationConfig,
  inject,
  isDevMode,
  provideAppInitializer,
  provideBrowserGlobalErrorListeners
} from '@angular/core';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { provideEffects } from '@ngrx/effects';
import { provideStore } from '@ngrx/store';
import { provideStoreDevtools } from '@ngrx/store-devtools';
import { routes } from './app.routes';
import { apiErrorInterceptor } from './core/http/api-error.interceptor';
import {
  AUTHENTICATION,
  ApplicationAuthenticationService
} from './core/auth/authentication';
import { PERSONAL_DATA_STORE } from './core/persistence/personal-data-store';
import { IndexedDbPersonalDataStore } from './core/persistence/indexeddb-personal-data-store';
import { clearAuthenticationScopedStateMetaReducer } from './core/auth/store/authentication.meta-reducer';
import { portfolioReducer } from './features/portfolio/store/portfolio.reducer';
import { PortfolioEffects } from './features/portfolio/store/portfolio.effects';
import { PortfolioApiService } from './features/portfolio/service/portfolio-api.service';
import { PortfolioStorageService } from './features/portfolio/service/portfolio-storage.service';
import { equityScannerReducer } from './features/equities/store/equity-scanner.reducer';
import { EquityScannerEffects } from './features/equities/store/equity-scanner.effects';
import { EquityScannerApiService } from './features/equities/service/equity-scanner-api.service';
import { riskReducer } from './features/risk/store/risk.reducer';
import { RiskEffects } from './features/risk/store/risk.effects';
import { RiskApiService } from './features/risk/service/risk-api.service';
import { tradingReducer } from './features/trading/store/trading.reducer';
import { TradingEffects } from './features/trading/store/trading.effects';
import { TradingApiService } from './features/trading/service/trading-api.service';
import { brokersReducer } from './features/brokers/store/brokers.reducer';
import { BrokersEffects } from './features/brokers/store/brokers.effects';
import { BrokersApiService } from './features/brokers/service/brokers-api.service';
import { intelligenceReducer } from './features/intelligence/store/intelligence.reducer';
import { IntelligenceEffects } from './features/intelligence/store/intelligence.effects';
import { IntelligenceApiService } from './features/intelligence/service/intelligence-api.service';
import { mutualFundsReducer } from './features/mutual-funds/store/mutual-funds.reducer';
import { MutualFundApiService } from './features/mutual-funds/service/mutual-fund-api.service';
import { MutualFundStorageService } from './features/mutual-funds/service/mutual-fund-storage.service';
import { ResearchWorkspaceService } from './features/watchlists-cart/service/research-workspace.service';
import { SettingsStorageService } from './features/settings/service/settings-storage.service';
import { UserProfileSettingsApiService } from './features/settings/service/user-profile-settings-api.service';
import { NotificationsApiService } from './features/notifications/service/notifications-api.service';
import { MarketDataApiService } from './features/market-data/service/market-data-api.service';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideRouter(routes),
    provideHttpClient(withInterceptors([apiErrorInterceptor])),
    provideAppInitializer(() =>
      inject(ApplicationAuthenticationService).initialize()
    ),
    {
      provide: AUTHENTICATION,
      useExisting: ApplicationAuthenticationService
    },
    ApplicationAuthenticationService,
    IndexedDbPersonalDataStore,
    { provide: PERSONAL_DATA_STORE, useExisting: IndexedDbPersonalDataStore },
    provideStore(
      {
        portfolio: portfolioReducer,
        equityScanner: equityScannerReducer,
        risk: riskReducer,
        trading: tradingReducer,
        brokers: brokersReducer,
        intelligence: intelligenceReducer,
        mutualFunds: mutualFundsReducer
      },
      { metaReducers: [clearAuthenticationScopedStateMetaReducer] }
    ),
    provideEffects([
      PortfolioEffects,
      EquityScannerEffects,
      RiskEffects,
      TradingEffects,
      BrokersEffects,
      IntelligenceEffects
    ]),
    PortfolioApiService,
    PortfolioStorageService,
    EquityScannerApiService,
    RiskApiService,
    TradingApiService,
    BrokersApiService,
    IntelligenceApiService,
    MutualFundApiService,
    MutualFundStorageService,
    ResearchWorkspaceService,
    SettingsStorageService,
    UserProfileSettingsApiService,
    NotificationsApiService,
    MarketDataApiService,
    provideStoreDevtools({ maxAge: 25, logOnly: !isDevMode() })
  ]
};
