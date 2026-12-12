import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { AUTHENTICATION, AuthenticationState } from '../../../core/auth/authentication';
import {
  SettingsPreferenceChange,
  SettingsStorageService
} from '../service/settings-storage.service';
import { SettingsComponent } from './settings.component';

describe('SettingsComponent', () => {
  const authenticationState = signal<AuthenticationState>({
    authenticated: true,
    displayName: 'Local user',
    mode: 'local',
    storageScope: { kind: 'local' },
    status: 'authenticated',
    error: null
  });
  const preferenceChanges = signal<SettingsPreferenceChange | null>(null);
  const storage = {
    preferenceChanges,
    getPreferences: vi.fn(),
    savePreferences: vi.fn()
  };

  beforeEach(async () => {
    vi.clearAllMocks();
    authenticationState.set({
      authenticated: true,
      displayName: 'Local user',
      mode: 'local',
      storageScope: { kind: 'local' },
      status: 'authenticated',
      error: null
    });
    preferenceChanges.set(null);
    storage.getPreferences.mockResolvedValue({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false
    });
    await TestBed.configureTestingModule({
      imports: [SettingsComponent],
      providers: [
        provideRouter([]),
        {
          provide: AUTHENTICATION,
          useValue: { state: authenticationState }
        },
        { provide: SettingsStorageService, useValue: storage }
      ]
    }).compileComponents();
  });

  it('loads and saves non-sensitive preferences locally', async () => {
    storage.savePreferences.mockResolvedValue('application-preferences');
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await new Promise(resolve => setTimeout(resolve, 0));

    fixture.componentInstance.form.setValue({
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: true,
      whatsappAlertsEnabled: false
    });
    await fixture.componentInstance.save();

    expect(storage.savePreferences).toHaveBeenCalledWith(
      {
        inAppMarketExitAlertsEnabled: false,
        emailAlertsEnabled: true,
        whatsappAlertsEnabled: false
      },
      'local'
    );
    expect(fixture.nativeElement.textContent).toContain('delivery are disabled');
  });

  it('shows local storage errors without substituting defaults', async () => {
    storage.getPreferences.mockRejectedValue(new Error('IndexedDB unavailable'));
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('IndexedDB unavailable');
    expect(fixture.componentInstance.error()).toContain('IndexedDB unavailable');
  });

  it('clears the previous account form and ignores its late read after a scope switch', async () => {
    let resolveAccountA!: (value: {
      inAppMarketExitAlertsEnabled: boolean;
      emailAlertsEnabled: boolean;
      whatsappAlertsEnabled: boolean;
    }) => void;
    let resolveAccountB!: (value: {
      inAppMarketExitAlertsEnabled: boolean;
      emailAlertsEnabled: boolean;
      whatsappAlertsEnabled: boolean;
    }) => void;
    const accountARead = new Promise<{
      inAppMarketExitAlertsEnabled: boolean;
      emailAlertsEnabled: boolean;
      whatsappAlertsEnabled: boolean;
    }>(resolve => {
      resolveAccountA = resolve;
    });
    const accountBRead = new Promise<{
      inAppMarketExitAlertsEnabled: boolean;
      emailAlertsEnabled: boolean;
      whatsappAlertsEnabled: boolean;
    }>(resolve => {
      resolveAccountB = resolve;
    });
    storage.getPreferences
      .mockReturnValueOnce(accountARead)
      .mockReturnValueOnce(accountBRead)
      .mockResolvedValueOnce({
        inAppMarketExitAlertsEnabled: false,
        emailAlertsEnabled: false,
        whatsappAlertsEnabled: true
      });

    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    expect(storage.getPreferences).toHaveBeenCalledTimes(1);

    authenticationState.set({
      authenticated: true,
      displayName: null,
      mode: 'oidc',
      storageScope: { kind: 'account', id: 'account-b' },
      status: 'authenticated',
      error: null
    });
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(storage.getPreferences).toHaveBeenCalledTimes(2);
    expect(fixture.componentInstance.ready()).toBe(false);
    expect(fixture.componentInstance.form.getRawValue()).toEqual({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false
    });

    resolveAccountB({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false
    });
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.componentInstance.form.getRawValue()).toEqual({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false
    });

    preferenceChanges.set({
      scopeKey: 'account-b',
      revision: 1
    });
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(storage.getPreferences).toHaveBeenCalledTimes(3);
    expect(fixture.componentInstance.form.getRawValue()).toEqual({
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: true
    });

    resolveAccountA({
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: true,
      whatsappAlertsEnabled: false
    });
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.componentInstance.form.getRawValue()).toEqual({
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: true
    });

    authenticationState.set({
      authenticated: false,
      displayName: null,
      mode: 'oidc',
      storageScope: null,
      status: 'unauthenticated',
      error: null
    });
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(fixture.componentInstance.ready()).toBe(false);
    expect(fixture.componentInstance.form.getRawValue()).toEqual({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false
    });
  });
});
