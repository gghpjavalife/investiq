import { Routes } from '@angular/router';

export const routes: Routes = [
  {
    path: 'portfolio',
    loadChildren: () =>
      import('./features/portfolio/portfolio.routes')
        .then(module => module.PORTFOLIO_ROUTES)
  },
  {
    path: 'dashboard',
    loadChildren: () =>
      import('./features/dashboard/dashboard.routes')
        .then(module => module.DASHBOARD_ROUTES)
  },
  {
    path: 'equities',
    loadChildren: () =>
      import('./features/equities/equities.routes')
        .then(module => module.EQUITIES_ROUTES)
  },
  {
    path: 'risk',
    loadChildren: () =>
      import('./features/risk/risk.routes')
        .then(module => module.RISK_ROUTES)
  },
  {
    path: 'trading',
    loadChildren: () =>
      import('./features/trading/trading.routes')
        .then(module => module.TRADING_ROUTES)
  },
  {
    path: 'brokers',
    loadChildren: () =>
      import('./features/brokers/brokers.routes')
        .then(module => module.BROKERS_ROUTES)
  },
  { path: '', redirectTo: 'dashboard', pathMatch: 'full' }
];
