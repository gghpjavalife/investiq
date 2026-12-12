import { Component, OnInit, inject } from '@angular/core';
import { CurrencyPipe, DecimalPipe } from '@angular/common';
import { MatCardModule } from '@angular/material/card';
import { MatTableModule } from '@angular/material/table';
import { Store } from '@ngrx/store';
import { PortfolioApiService } from '../service/portfolio-api.service';
import { PortfolioStorageService } from '../service/portfolio-storage.service';
import * as actions from '../store/portfolio.actions';
import {
  selectCalculatedHoldings,
  selectPortfolioError,
  selectPortfolioLoading,
  selectPortfolioSummary
} from '../store/portfolio.selectors';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';

@Component({
  selector: 'app-portfolio',
  standalone: true,
  providers: [PortfolioApiService, PortfolioStorageService],
  imports: [
    MatCardModule,
    MatTableModule,
    CurrencyPipe,
    DecimalPipe,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './portfolio.component.html',
  styleUrl: './portfolio.component.scss'
})
export class PortfolioComponent implements OnInit {
  private readonly store = inject(Store);

  readonly holdings = this.store.selectSignal(selectCalculatedHoldings);
  readonly summary = this.store.selectSignal(selectPortfolioSummary);
  readonly loading = this.store.selectSignal(selectPortfolioLoading);
  readonly error = this.store.selectSignal(selectPortfolioError);
  readonly columns = [
    'symbol',
    'quantity',
    'marketPrice',
    'marketValue',
    'profitLoss',
    'returnPercentage',
    'allocationPercentage'
  ];

  ngOnInit(): void {
    this.store.dispatch(actions.loadPortfolio());
  }

  recalculate(): void {
    this.store.dispatch(actions.calculatePortfolio({
      holdings: this.holdings().length === 0
        ? []
        : this.holdings().map(holding => ({
            symbol: holding.symbol,
            quantity: holding.quantity,
            averageCost: holding.averageCost,
            marketPrice: holding.marketPrice
          }))
    }));
  }
}
