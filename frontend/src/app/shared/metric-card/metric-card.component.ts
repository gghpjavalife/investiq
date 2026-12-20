import { Component, input } from '@angular/core';
import { MatCardModule } from '@angular/material/card';

export type MetricCardIcon =
  | 'savings'
  | 'account_balance_wallet'
  | 'payments'
  | 'trending_up';

@Component({
  selector: 'app-metric-card',
  standalone: true,
  imports: [MatCardModule],
  template: `
    <mat-card>
      <mat-card-title>
        @if (icon(); as icon) {
          <svg class="metric-card-icon" viewBox="0 0 24 24" aria-hidden="true">
            @switch (icon) {
              @case ('savings') {
                <path d="M19 5h-2.18c-.38-.5-.9-.88-1.42-1.32l-1.1-.94c-.7-.59-1.72-.59-2.42 0l-1.1.94C11.18 4.12 10.66 4.5 10.28 5H5C3.9 5 3 5.9 3 7v3c0 .55.45 1 1 1h1.04c.42 2.84 2.88 5 5.96 5s5.54-2.16 5.96-5H19c.55 0 1-.45 1-1V7c0-1.1-.9-2-2-2zm-7 9c-1.66 0-3-1.34-3-3s1.34-3 3-3 3 1.34 3 3-1.34 3-3 3zM5 9V7h3.27c-.7.54-1.18 1.3-1.27 2H5zm14 0h-1c-.2-1.52-1.1-2.83-2.4-3.57l.13-.11H19v3.68z" />
              }
              @case ('account_balance_wallet') {
                <path d="M21 18V6c0-1.1-.9-2-2-2H5C3.9 4 3 4.9 3 6v12c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2zM5 6h14v2H5V6zm0 12v-8h14v8H5zm11-5h-3v2h3v-2z" />
              }
              @case ('payments') {
                <path d="M20 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2zm0 14H4v-6h16v6zm0-8H4V6h16v4zm-11 5c-.83 0-1.5.67-1.5 1.5S8.17 18 9 18s1.5-.67 1.5-1.5S9.83 15 9 15z" />
              }
              @case ('trending_up') {
                <path d="M16 6l2.29 2.29-4.88 4.88-4-4L2 15.59 3.41 17l6-6 4 4 6.3-6.29L22 11V6z" />
              }
            }
          </svg>
        }
        {{ label() }}
        @if (helpText(); as help) {
          <span
            class="metric-card-help"
            tabindex="0"
            [attr.title]="help"
            [attr.aria-label]="help">i</span>
        }
      </mat-card-title>
      <mat-card-content>
        <span>{{ value() }}</span>
        @if (status(); as status) {
          <span
            class="metric-card-status"
            [attr.data-status]="status.toLowerCase()"
            [attr.aria-label]="'Data status: ' + status">
            {{ status }}
          </span>
        }
      </mat-card-content>
    </mat-card>
  `,
  styles: [`
    .metric-card-help {
      display: inline-flex;
      width: 0.95rem;
      height: 0.95rem;
      align-items: center;
      justify-content: center;
      margin-left: 0.3rem;
      border: 1px solid #d4af37;
      border-radius: 50%;
      color: #d4af37;
      font-size: 0.62rem;
      font-weight: 700;
      line-height: 1;
      vertical-align: middle;
      cursor: help;
    }

    .metric-card-help:focus-visible {
      outline: 2px solid #e6b800;
      outline-offset: 2px;
    }

    .metric-card-status {
      display: inline-flex;
      align-items: center;
      min-height: 1.15rem;
      padding: 0.05rem 0.4rem;
      border: 1px solid rgb(217 119 6 / 65%);
      border-radius: 999px;
      color: #fed7aa;
      font-size: 0.64rem;
      font-weight: 700;
      line-height: 1.2;
      white-space: nowrap;
    }

    .metric-card-status[data-status="unavailable"] {
      border-color: rgb(148 163 184 / 65%);
      color: #cbd5e1;
    }
  `]
})
export class MetricCardComponent {
  readonly label = input.required<string>();
  readonly value = input<string | null>(null);
  readonly icon = input<MetricCardIcon | null>(null);
  readonly helpText = input<string | null>(null);
  readonly status = input<string | null>(null);
}
