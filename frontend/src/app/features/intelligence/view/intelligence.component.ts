import { Component, inject } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { Store } from '@ngrx/store';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { analyzeIntelligence } from '../store/intelligence.actions';
import {
  selectIntelligenceError,
  selectIntelligenceLoading,
  selectIntelligenceResponse,
  selectIntelligenceStale
} from '../store/intelligence.selectors';

@Component({
  selector: 'app-intelligence',
  standalone: true,
  imports: [
    DecimalPipe,
    MatButtonModule,
    MatCardModule,
    ErrorMessageComponent,
    LoadingComponent
  ],
  templateUrl: './intelligence.component.html',
  styleUrl: './intelligence.component.scss'
})
export class IntelligenceComponent {
  private readonly store = inject(Store);

  readonly response = this.store.selectSignal(selectIntelligenceResponse);
  readonly loading = this.store.selectSignal(selectIntelligenceLoading);
  readonly error = this.store.selectSignal(selectIntelligenceError);
  readonly stale = this.store.selectSignal(selectIntelligenceStale);

  runFixtureAnalysis(): void {
    this.store.dispatch(analyzeIntelligence({
      request: {
        analysisType: 'PORTFOLIO_REVIEW',
        livePrices: { RELIANCE: 110, TCS: 105 },
        candidateTickers: ['RELIANCE']
      }
    }));
  }

  formatAnalysisTime(value: string): string {
    const date = new Date(value);
    if (!value || Number.isNaN(date.getTime())) {
      return 'Analysis time unavailable';
    }

    const parts = new Intl.DateTimeFormat('en-GB', {
      timeZone: 'Asia/Kolkata',
      day: '2-digit',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hourCycle: 'h23'
    }).formatToParts(date);
    const part = (type: Intl.DateTimeFormatPartTypes) =>
      parts.find(item => item.type === type)?.value ?? '';
    return `${part('day')} ${part('month')} ${part('year')} · `
      + `${part('hour')}:${part('minute')}:${part('second')} IST`;
  }
}
