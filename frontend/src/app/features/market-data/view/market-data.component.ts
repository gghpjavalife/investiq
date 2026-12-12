import { DatePipe, DecimalPipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import {
  MarketDataSnapshot,
  MarketDataStatus,
  MarketQuote,
  OhlcvBar,
  SchedulerStatus
} from '../model/market-data.models';
import { MarketDataApiService } from '../service/market-data-api.service';

@Component({
  selector: 'app-market-data',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    DatePipe,
    DecimalPipe,
    MatButtonModule,
    MatCardModule,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './market-data.component.html',
  styleUrl: './market-data.component.scss'
})
export class MarketDataComponent implements OnInit {
  private readonly api = inject(MarketDataApiService);

  readonly instrumentKey = 'NSE_EQ|TEST000001';
  readonly status = signal<MarketDataStatus | null>(null);
  readonly quote = signal<MarketDataSnapshot<MarketQuote | null> | null>(null);
  readonly candles = signal<MarketDataSnapshot<OhlcvBar[]> | null>(null);
  readonly scheduler = signal<SchedulerStatus | null>(null);
  readonly loading = signal(true);
  readonly stale = signal(false);
  readonly error = signal<string | null>(null);
  readonly message = signal<string | null>(null);

  private hasSuccessfulLoad = false;

  ngOnInit(): void {
    void this.load();
  }

  async load(): Promise<void> {
    this.loading.set(true);
    this.error.set(null);
    this.message.set(null);
    const results = await Promise.allSettled([
      firstValueFrom(this.api.getStatus()),
      firstValueFrom(this.api.getQuote(this.instrumentKey)),
      firstValueFrom(this.api.getDailyCandles(this.instrumentKey)),
      firstValueFrom(this.api.getSchedulerStatus())
    ]);
    const failures: string[] = [];

    if (results[0].status === 'fulfilled') {
      this.status.set(results[0].value);
    } else {
      failures.push(this.errorText(results[0].reason, 'Market-data status is unavailable.'));
    }
    if (results[1].status === 'fulfilled') {
      this.quote.set(results[1].value);
    } else {
      failures.push(this.errorText(results[1].reason, 'Quote data is unavailable.'));
    }
    if (results[2].status === 'fulfilled') {
      this.candles.set(results[2].value);
    } else {
      failures.push(this.errorText(results[2].reason, 'Daily history is unavailable.'));
    }
    if (results[3].status === 'fulfilled') {
      this.scheduler.set(results[3].value);
    } else {
      failures.push(this.errorText(results[3].reason, 'Job status is unavailable.'));
    }

    const loadedSuccessfully = results.every(result => result.status === 'fulfilled');
    if (loadedSuccessfully) {
      this.hasSuccessfulLoad = true;
    }
    this.error.set(failures.length ? failures.join(' ') : null);
    this.stale.set(
      (failures.length > 0 && this.hasSuccessfulLoad)
      || this.status()?.metadata.freshness === 'STALE'
      || this.status()?.metadata.freshness === 'FUTURE_TIMESTAMP'
      || this.quote()?.metadata.freshness === 'STALE'
      || this.quote()?.metadata.freshness === 'FUTURE_TIMESTAMP'
      || this.candles()?.metadata.freshness === 'STALE'
      || this.candles()?.metadata.freshness === 'FUTURE_TIMESTAMP'
    );
    if (this.status()?.available === false) {
      this.message.set('No market-data provider is connected; the displayed sample is fixture-only.');
    }
    this.loading.set(false);
  }

  private errorText(error: unknown, fallback: string): string {
    return error instanceof Error ? error.message : fallback;
  }
}
