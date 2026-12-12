import { Component, inject } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { MatCardModule } from '@angular/material/card';
import { MatButtonModule } from '@angular/material/button';
import { Store } from '@ngrx/store';
import { researchTrade } from '../store/trading.actions';
import {
  selectTradeResearch,
  selectTradingError,
  selectTradingLoading,
  selectTradingStale
} from '../store/trading.selectors';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';

@Component({
  selector: 'app-trading',
  standalone: true,
  imports: [
    DecimalPipe,
    MatCardModule,
    MatButtonModule,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './trading.component.html',
  styleUrl: './trading.component.scss'
})
export class TradingComponent {
  private readonly store = inject(Store);

  readonly research = this.store.selectSignal(selectTradeResearch);
  readonly loading = this.store.selectSignal(selectTradingLoading);
  readonly error = this.store.selectSignal(selectTradingError);
  readonly stale = this.store.selectSignal(selectTradingStale);

  researchTrade(): void {
    this.store.dispatch(researchTrade({
      params: {
        ticker: 'RELIANCE',
        currentPrice: 110,
        entryPrice: 100,
        targetPrice: 120,
        stopLoss: 90,
        suppliedRiskRewardRatio: 999,
        confidenceScore: 80,
        holdingPeriod: '2-6 weeks',
        allocatableCash: 250
      }
    }));
  }
}
