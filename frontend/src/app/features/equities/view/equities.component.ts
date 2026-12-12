import { Component, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { MatTableModule } from '@angular/material/table';
import { MatCardModule } from '@angular/material/card';
import { MatButtonModule } from '@angular/material/button';
import { Store } from '@ngrx/store';
import { runScannerPipeline, scanEquities } from '../store/equity-scanner.actions';
import {
  selectScannerError,
  selectScannerLoading,
  selectScannerResults,
  selectScannerStale,
  selectScannerPipeline
} from '../store/equity-scanner.selectors';
import { ScannerFilters } from '../model/equity-scanner.models';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { ResearchWorkspaceService } from '../../watchlists-cart/service/research-workspace.service';
import { ScannerResult } from '../model/equity-scanner.models';

@Component({
  selector: 'app-equities',
  standalone: true,
  imports: [
    MatTableModule,
    MatCardModule,
    MatButtonModule,
    RouterLink,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './equities.component.html',
  styleUrl: './equities.component.scss'
})
export class EquitiesComponent {
  private readonly store = inject(Store);
  private readonly researchWorkspace = inject(ResearchWorkspaceService);

  readonly results = this.store.selectSignal(selectScannerResults);
  readonly loading = this.store.selectSignal(selectScannerLoading);
  readonly error = this.store.selectSignal(selectScannerError);
  readonly stale = this.store.selectSignal(selectScannerStale);
  readonly pipeline = this.store.selectSignal(selectScannerPipeline);
  readonly workspaceMessage = signal<string | null>(null);
  readonly workspaceError = signal<string | null>(null);
  readonly columns = [
    'rank',
    'ticker',
    'recommendation',
    'price',
    'rsi',
    'positive',
    'score',
    'passes',
    'research'
  ];
  readonly minimumPrice = signal(20);
  readonly maximumPrice = signal(5000);
  readonly minimumRsi = signal(35);
  readonly maximumRsi = signal(70);
  readonly minimumVolume = signal(100000);
  readonly requireAboveSma50 = signal(true);

  scan(): void {
    const filters: ScannerFilters = {
      minimumPrice: this.minimumPrice(),
      maximumPrice: this.maximumPrice(),
      minimumRsi: this.minimumRsi(),
      maximumRsi: this.maximumRsi(),
      minimumAverageVolume: this.minimumVolume(),
      requireAboveSma50: this.requireAboveSma50(),
      minimumRelativeVolume: 0,
      minimumAtrPct: 0
    };
    this.store.dispatch(scanEquities({ filters, rows: [] }));
  }

  async runPipeline(): Promise<void> {
    this.workspaceError.set(null);
    this.workspaceMessage.set(null);
    try {
      const symbols = await this.researchWorkspace.getWatchlist();
      this.store.dispatch(runScannerPipeline({ symbols }));
    } catch (error: unknown) {
      this.workspaceError.set(
        error instanceof Error ? error.message : 'Could not load the watchlist for scanning.'
      );
    }
  }

  async addToWatchlist(row: ScannerResult): Promise<void> {
    this.workspaceMessage.set(null);
    this.workspaceError.set(null);
    try {
      const result = await this.researchWorkspace.addScannerSymbols([row]);
      this.workspaceMessage.set(
        result.added
          ? `${row.ticker} added to the watchlist.`
          : `${row.ticker} is already in the watchlist.`
      );
    } catch (error: unknown) {
      this.workspaceError.set(
        error instanceof Error ? error.message : 'Could not save the watchlist.'
      );
    }
  }

  async addToCart(row: ScannerResult): Promise<void> {
    this.workspaceMessage.set(null);
    this.workspaceError.set(null);
    try {
      const result = await this.researchWorkspace.addScannerRows([row]);
      this.workspaceMessage.set(
        result.result.added
          ? `${row.ticker} added to the research cart.`
          : `${row.ticker} was already in the cart; its saved snapshot was refreshed.`
      );
    } catch (error: unknown) {
      this.workspaceError.set(
        error instanceof Error ? error.message : 'Could not save the research cart.'
      );
    }
  }
}
