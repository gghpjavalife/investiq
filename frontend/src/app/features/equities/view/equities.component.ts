import { Component, inject, signal } from '@angular/core';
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

@Component({
  selector: 'app-equities',
  standalone: true,
  imports: [
    MatTableModule,
    MatCardModule,
    MatButtonModule,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './equities.component.html',
  styleUrl: './equities.component.scss'
})
export class EquitiesComponent {
  private readonly store = inject(Store);

  readonly results = this.store.selectSignal(selectScannerResults);
  readonly loading = this.store.selectSignal(selectScannerLoading);
  readonly error = this.store.selectSignal(selectScannerError);
  readonly stale = this.store.selectSignal(selectScannerStale);
  readonly pipeline = this.store.selectSignal(selectScannerPipeline);
  readonly columns = [
    'rank',
    'ticker',
    'recommendation',
    'price',
    'rsi',
    'positive',
    'score',
    'passes'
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

  runPipeline(): void {
    this.store.dispatch(runScannerPipeline());
  }
}
