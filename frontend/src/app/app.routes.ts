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
    path: 'debts',
    loadComponent: () =>
      import('./features/explore/view/coming-soon.component')
        .then(module => module.ComingSoonComponent)
  },
  {
    path: 'derivatives',
    loadComponent: () =>
      import('./features/explore/view/coming-soon.component')
        .then(module => module.ComingSoonComponent)
  },
  {
    path: 'positions',
    loadComponent: () =>
      import('./features/explore/view/coming-soon.component')
        .then(module => module.ComingSoonComponent)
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
  {
    path: 'intelligence',
    loadChildren: () =>
      import('./features/intelligence/intelligence.routes')
        .then(module => module.INTELLIGENCE_ROUTES)
  },
  {
    path: 'explore',
    children: [
      {
        path: 'mutual-funds',
        loadComponent: () =>
          import('./features/explore/view/coming-soon.component')
            .then(module => module.ComingSoonComponent)
      }
    ]
  },
  {
    path: 'mutual-funds',
    loadChildren: () =>
      import('./features/mutual-funds/mutual-funds.routes')
        .then(module => module.MUTUAL_FUNDS_ROUTES)
  },
  {
    path: 'watchlists-cart',
    loadChildren: () =>
      import('./features/watchlists-cart/watchlists-cart.routes')
        .then(module => module.WATCHLISTS_CART_ROUTES)
  },
  {
    path: 'settings',
    loadChildren: () =>
      import('./features/settings/settings.routes')
        .then(module => module.SETTINGS_ROUTES)
  },
  {
    path: 'notifications',
    loadChildren: () =>
      import('./features/notifications/notifications.routes')
        .then(module => module.NOTIFICATIONS_ROUTES)
  },
  {
    path: 'market-data',
    loadChildren: () =>
      import('./features/market-data/market-data.routes')
        .then(module => module.MARKET_DATA_ROUTES)
  },
  { path: '', redirectTo: 'dashboard', pathMatch: 'full' }
];
