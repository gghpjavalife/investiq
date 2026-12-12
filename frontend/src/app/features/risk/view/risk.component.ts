import { Component, inject } from '@angular/core';
import { MatCardModule } from '@angular/material/card';
import { MatButtonModule } from '@angular/material/button';
import { Store } from '@ngrx/store';
import { assessRisk } from '../store/risk.actions';
import {
  selectRiskAssessment,
  selectRiskError,
  selectRiskLoading,
  selectRiskStale
} from '../store/risk.selectors';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';

@Component({
  selector: 'app-risk',
  standalone: true,
  imports: [
    MatCardModule,
    MatButtonModule,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './risk.component.html',
  styleUrl: './risk.component.scss'
})
export class RiskComponent {
  private readonly store = inject(Store);

  readonly assessment = this.store.selectSignal(selectRiskAssessment);
  readonly loading = this.store.selectSignal(selectRiskLoading);
  readonly error = this.store.selectSignal(selectRiskError);
  readonly stale = this.store.selectSignal(selectRiskStale);

  assess(): void {
    this.store.dispatch(assessRisk({
      params: {
        now: new Date().toISOString(),
        realizedDailyLossPct: 0,
        activePositionsCount: 0,
        cashBalance: 0,
        maxAllocationPct: 100,
        enabledRules: [1, 2, 3, 4, 5, 6],
        sectorHoldings: [],
        candidates: []
      }
    }));
  }
}
