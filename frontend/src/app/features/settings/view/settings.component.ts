import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { ApplicationPreferences } from '../model/application-preferences.models';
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
export class SettingsComponent implements OnInit {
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

  private hasLoaded = false;

  ngOnInit(): void {
    void this.load();
  }

  async load(): Promise<void> {
    this.loading.set(true);
    this.error.set(null);
    this.message.set(null);
    try {
      const preferences = await this.storage.getPreferences();
      this.form.setValue(preferences);
      this.ready.set(true);
      this.hasLoaded = true;
      this.stale.set(false);
    } catch (error: unknown) {
      this.error.set(
        error instanceof Error ? error.message : 'Could not load local settings.'
      );
      this.stale.set(this.hasLoaded);
    } finally {
      this.loading.set(false);
    }
  }

  async save(): Promise<void> {
    const preferences: ApplicationPreferences = this.form.getRawValue();
    this.saving.set(true);
    this.error.set(null);
    this.message.set(null);
    try {
      await this.storage.savePreferences(preferences);
      this.ready.set(true);
      this.hasLoaded = true;
      this.stale.set(false);
      this.message.set('Preferences saved in this browser.');
    } catch (error: unknown) {
      this.error.set(
        error instanceof Error ? error.message : 'Could not save local settings.'
      );
      this.stale.set(false);
    } finally {
      this.saving.set(false);
    }
  }
}
