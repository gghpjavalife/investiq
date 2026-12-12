import { ChangeDetectionStrategy, Component, effect, inject, signal } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { AUTHENTICATION, AuthenticationState } from '../../../core/auth/authentication';
import {
  ApplicationPreferences,
  DEFAULT_APPLICATION_PREFERENCES
} from '../model/application-preferences.models';
import { SettingsStorageService } from '../service/settings-storage.service';

@Component({
  selector: 'app-settings',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    ReactiveFormsModule,
    RouterLink,
    MatButtonModule,
    MatCardModule,
    MatCheckboxModule,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './settings.component.html',
  styleUrl: './settings.component.scss'
})
export class SettingsComponent {
  private readonly authentication = inject(AUTHENTICATION);
  private readonly storage = inject(SettingsStorageService);

  readonly loading = signal(true);
  readonly ready = signal(false);
  readonly saving = signal(false);
  readonly error = signal<string | null>(null);
  readonly stale = signal(false);
  readonly message = signal<string | null>(null);
  readonly form = new FormGroup({
    inAppMarketExitAlertsEnabled: new FormControl(true, { nonNullable: true }),
    emailAlertsEnabled: new FormControl(false, { nonNullable: true }),
    whatsappAlertsEnabled: new FormControl(false, { nonNullable: true })
  });

  private activeScopeKey: string | null | undefined;
  private scopeGeneration = 0;
  private observedPreferenceRevision = 0;

  constructor() {
    effect(() => {
      const scopeKey = this.scopeKey(this.authentication.state());
      const preferenceChange = this.storage.preferenceChanges();
      if (scopeKey === this.activeScopeKey) {
        if (
          scopeKey !== null
          && preferenceChange?.scopeKey === scopeKey
          && preferenceChange.revision !== this.observedPreferenceRevision
        ) {
          this.observedPreferenceRevision = preferenceChange.revision;
          const generation = ++this.scopeGeneration;
          this.resetForScope(scopeKey);
          void this.loadForScope(scopeKey, generation);
        }
        return;
      }

      this.activeScopeKey = scopeKey;
      this.observedPreferenceRevision =
        preferenceChange?.scopeKey === scopeKey
          ? preferenceChange.revision
          : 0;
      const generation = ++this.scopeGeneration;
      this.resetForScope(scopeKey);
      if (scopeKey !== null) {
        void this.loadForScope(scopeKey, generation);
      }
    });
  }

  private async loadForScope(
    scopeKey: string,
    generation: number
  ): Promise<void> {
    try {
      const preferences = await this.storage.getPreferences();
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.form.setValue(preferences);
      this.ready.set(true);
    } catch (error: unknown) {
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.error.set(
        error instanceof Error ? error.message : 'Could not load local settings.'
      );
    } finally {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.loading.set(false);
      }
    }
  }

  async save(): Promise<void> {
    const scopeKey = this.activeScopeKey;
    if (scopeKey === null || scopeKey === undefined || !this.ready()) {
      this.error.set('Settings are unavailable without a verified storage scope.');
      return;
    }

    const generation = this.scopeGeneration;
    const preferences: ApplicationPreferences = this.form.getRawValue();
    this.saving.set(true);
    this.error.set(null);
    this.message.set(null);
    try {
      await this.storage.savePreferences(preferences, scopeKey);
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.ready.set(true);
      this.stale.set(false);
      this.message.set('Preferences saved in this browser.');
    } catch (error: unknown) {
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.error.set(
        error instanceof Error ? error.message : 'Could not save local settings.'
      );
      this.stale.set(false);
    } finally {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.saving.set(false);
      }
    }
  }

  private resetForScope(scopeKey: string | null): void {
    this.form.reset({ ...DEFAULT_APPLICATION_PREFERENCES }, { emitEvent: false });
    this.loading.set(scopeKey !== null);
    this.ready.set(false);
    this.saving.set(false);
    this.error.set(null);
    this.stale.set(false);
    this.message.set(null);
  }

  private scopeKey(state: AuthenticationState): string | null {
    if (
      state.status !== 'authenticated'
      || !state.authenticated
      || state.storageScope === null
    ) {
      return null;
    }
    return state.storageScope.kind === 'local'
      ? 'local'
      : state.storageScope.id;
  }

  private isCurrentScope(scopeKey: string, generation: number): boolean {
    return this.scopeGeneration === generation
      && this.activeScopeKey === scopeKey
      && this.scopeKey(this.authentication.state()) === scopeKey;
  }
}
