import { Component, OnInit, inject } from '@angular/core';
import { CurrencyPipe, DecimalPipe } from '@angular/common';
import { MatCardModule } from '@angular/material/card';
import { MatButtonModule } from '@angular/material/button';
import { RouterLink } from '@angular/router';
import { Store } from '@ngrx/store';
import { loadPortfolio } from '../../portfolio/store/portfolio.actions';
import {
  selectCalculatedHoldings,
  selectPortfolioError,
  selectPortfolioLoading,
  selectPortfolioSummary
} from '../../portfolio/store/portfolio.selectors';
import { MetricCardComponent } from '../../../shared/metric-card/metric-card.component';
import {
  AllocationChartComponent,
  AllocationSlice
} from '../../../shared/allocation-chart/allocation-chart.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';

@Component({
  selector: 'app-dashboard',
  standalone: true,
  imports: [
    MatCardModule,
    MatButtonModule,
    RouterLink,
    CurrencyPipe,
    DecimalPipe,
    MetricCardComponent,
    AllocationChartComponent,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './dashboard.component.html',
  styleUrl: './dashboard.component.scss'
})
export class DashboardComponent implements OnInit {
  private readonly store = inject(Store);

  readonly summary = this.store.selectSignal(selectPortfolioSummary);
  readonly holdings = this.store.selectSignal(selectCalculatedHoldings);
  readonly loading = this.store.selectSignal(selectPortfolioLoading);
  readonly error = this.store.selectSignal(selectPortfolioError);

  readonly allocationColors = ['#3758f9', '#14b8a6', '#f59e0b', '#ef4444', '#8b5cf6'];

  ngOnInit(): void {
    this.store.dispatch(loadPortfolio());
  }

  allocationSlices(): AllocationSlice[] {
    return this.holdings().map((holding, index) => ({
      label: holding.symbol,
      percentage: holding.allocationPercentage,
      color: this.allocationColors[index % this.allocationColors.length]
    }));
  }
}
