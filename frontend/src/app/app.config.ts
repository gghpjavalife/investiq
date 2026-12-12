import { ApplicationConfig, isDevMode, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { provideEffects } from '@ngrx/effects';
import { provideStore } from '@ngrx/store';
import { provideStoreDevtools } from '@ngrx/store-devtools';
import { routes } from './app.routes';
import { apiErrorInterceptor } from './core/http/api-error.interceptor';
import { AUTHENTICATION, AnonymousAuthenticationService } from './core/auth/authentication';
import { PERSONAL_DATA_STORE } from './core/persistence/personal-data-store';
import { IndexedDbPersonalDataStore } from './core/persistence/indexeddb-personal-data-store';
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

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideRouter(routes),
    provideHttpClient(withInterceptors([apiErrorInterceptor])),
    { provide: AUTHENTICATION, useExisting: AnonymousAuthenticationService },
    AnonymousAuthenticationService,
    IndexedDbPersonalDataStore,
    { provide: PERSONAL_DATA_STORE, useExisting: IndexedDbPersonalDataStore },
    provideStore({
      portfolio: portfolioReducer,
      equityScanner: equityScannerReducer,
      risk: riskReducer,
      trading: tradingReducer,
      brokers: brokersReducer
    }),
    provideEffects([PortfolioEffects, EquityScannerEffects, RiskEffects, TradingEffects, BrokersEffects]),
    PortfolioApiService,
    PortfolioStorageService,
    EquityScannerApiService,
    RiskApiService,
    TradingApiService,
    BrokersApiService,
    provideStoreDevtools({ maxAge: 25, logOnly: !isDevMode() })
  ]
};
