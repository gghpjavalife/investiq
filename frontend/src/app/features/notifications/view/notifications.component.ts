import { DatePipe, DecimalPipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import {
  FormControl,
  FormGroup,
  ReactiveFormsModule,
  Validators
} from '@angular/forms';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { ApplicationPreferences } from '../../settings/model/application-preferences.models';
import { SettingsStorageService } from '../../settings/service/settings-storage.service';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import {
  MarketExitEvaluation,
  MarketExitEvaluationRequest,
  NotificationChannelConfiguration
} from '../model/notification.models';
import { NotificationsApiService } from '../service/notifications-api.service';
import { NotificationSessionService } from '../service/notification-session.service';

@Component({
  selector: 'app-notifications',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    DatePipe,
    DecimalPipe,
    ReactiveFormsModule,
    RouterLink,
    MatButtonModule,
    MatCardModule,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './notifications.component.html',
  styleUrl: './notifications.component.scss'
})
export class NotificationsComponent implements OnInit {
  private readonly api = inject(NotificationsApiService);
  private readonly settings = inject(SettingsStorageService);
  private readonly session = inject(NotificationSessionService);

  readonly configuration = signal<NotificationChannelConfiguration[]>([]);
  readonly preferences = signal<ApplicationPreferences | null>(null);
  readonly history = this.session.history;
  readonly evaluation = signal<MarketExitEvaluation | null>(null);
  readonly loading = signal(true);
  readonly error = signal<string | null>(null);
  readonly stale = signal(false);
  readonly message = signal<string | null>(null);
  readonly form = new FormGroup({
    ticker: new FormControl('', {
      nonNullable: true,
      validators: [Validators.required]
    }),
    previousHighWater: new FormControl('', {
      nonNullable: true,
      validators: [Validators.min(0.0000001)]
    }),
    lastTradedPrice: new FormControl('', {
      nonNullable: true,
      validators: [Validators.required, Validators.min(0.0000001)]
    }),
    dailyAtr: new FormControl('', {
      nonNullable: true,
      validators: [Validators.required, Validators.min(0.0000001)]
    })
  });

  private hasSuccessfulLoad = false;

  ngOnInit(): void {
    void this.load();
  }

  async load(): Promise<void> {
    this.loading.set(true);
    this.error.set(null);
    this.message.set(null);
    const errors: string[] = [];
    const [configurationResult, preferencesResult] = await Promise.allSettled([
      firstValueFrom(this.api.configuration()),
      this.settings.getPreferences()
    ]);

    if (configurationResult.status === 'fulfilled') {
      this.configuration.set(configurationResult.value.channels);
    } else {
      errors.push(this.errorMessage(
        configurationResult.reason,
        'Could not load delivery configuration.'
      ));
    }
    if (preferencesResult.status === 'fulfilled') {
      this.preferences.set(preferencesResult.value);
    } else {
      errors.push(this.errorMessage(
        preferencesResult.reason,
        'Could not load local notification preferences.'
      ));
    }

    const loadedSuccessfully = configurationResult.status === 'fulfilled'
      && preferencesResult.status === 'fulfilled';
    if (loadedSuccessfully) {
      this.hasSuccessfulLoad = true;
    }
    this.error.set(errors.length ? errors.join(' ') : null);
    this.stale.set(errors.length > 0 && this.hasSuccessfulLoad);
    this.loading.set(false);
  }

  async evaluateMarketExit(): Promise<void> {
    this.form.markAllAsTouched();
    if (this.form.invalid) {
      this.error.set('Enter a ticker, positive price, and positive daily ATR.');
      return;
    }
    const preferences = this.preferences();
    if (!preferences) {
      this.error.set('Local notification preferences are unavailable.');
      return;
    }

    const values = this.form.getRawValue();
    const request: MarketExitEvaluationRequest = {
      ticker: values.ticker.trim().toUpperCase(),
      previousHighWater: values.previousHighWater.trim()
        ? Number(values.previousHighWater)
        : null,
      lastTradedPrice: Number(values.lastTradedPrice),
      dailyAtr: Number(values.dailyAtr)
    };
    if (
      !request.ticker
      || (request.previousHighWater !== null
        && (!Number.isFinite(request.previousHighWater) || request.previousHighWater <= 0))
      || !Number.isFinite(request.lastTradedPrice)
      || request.lastTradedPrice <= 0
      || !Number.isFinite(request.dailyAtr)
      || request.dailyAtr <= 0
    ) {
      this.error.set('Enter a ticker, positive price, and positive daily ATR.');
      return;
    }

    this.loading.set(true);
    this.error.set(null);
    this.message.set(null);
    try {
      const result = await firstValueFrom(this.api.evaluateMarketExit(request));
      this.evaluation.set(result);
      if (result.alertTriggered && preferences.inAppMarketExitAlertsEnabled) {
        this.session.record(result);
        this.message.set('Market Exit condition recorded in this session. No message was sent.');
      } else if (result.alertTriggered) {
        this.message.set('Market Exit condition met; in-app alert preference is off. No message was sent.');
      } else {
        this.message.set('No Market Exit alert condition. No message was sent.');
      }
      this.stale.set(false);
    } catch (error: unknown) {
      this.error.set(this.errorMessage(error, 'Could not evaluate the Market Exit rule.'));
      this.stale.set(this.evaluation() !== null);
    } finally {
      this.loading.set(false);
    }
  }

  clearHistory(): void {
    this.session.clear();
  }

  private errorMessage(error: unknown, fallback: string): string {
    return error instanceof Error ? error.message : fallback;
  }
}
