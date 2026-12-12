import { Component, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatToolbarModule } from '@angular/material/toolbar';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { AUTHENTICATION } from './core/auth/authentication';

@Component({
  imports: [MatButtonModule, MatToolbarModule, RouterLink, RouterLinkActive, RouterOutlet],
  selector: 'app-root',
  styleUrl: './app.scss',
  templateUrl: './app.html',
})
export class App {
  readonly authenticationState = inject(AUTHENTICATION).state;
  protected readonly title = 'InvestIQ';
  protected readonly navigationLinks = [
    { label: 'Dashboard', path: '/dashboard' },
    { label: 'Portfolio', path: '/portfolio' },
    { label: 'Equities', path: '/equities' },
    { label: 'Risk', path: '/risk' },
    { label: 'Trading', path: '/trading' },
    { label: 'Brokers', path: '/brokers' },
    { label: 'Intelligence', path: '/intelligence' },
    { label: 'Mutual Funds', path: '/mutual-funds' },
    { label: 'Watchlists & Cart', path: '/watchlists-cart' },
    { label: 'Settings', path: '/settings' },
    { label: 'Notifications', path: '/notifications' },
    { label: 'Market Data', path: '/market-data' }
  ];
}
