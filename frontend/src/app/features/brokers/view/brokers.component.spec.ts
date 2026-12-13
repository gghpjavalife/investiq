import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { provideStore } from '@ngrx/store';
import { initialBrokersState } from '../store/brokers.reducer';
import { initiateBrokerConnection } from '../store/brokers.actions';
import { Store } from '@ngrx/store';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { vi } from 'vitest';
import { BrokersComponent } from './brokers.component';
import { AUTHENTICATION } from '../../../core/auth/authentication';
import { signal } from '@angular/core';
import { SettingsStorageService } from '../../settings/service/settings-storage.service';
import { DEFAULT_APPLICATION_PREFERENCES } from '../../settings/model/application-preferences.models';

describe('BrokersComponent', () => {
  const consentPreferences = {
    ...DEFAULT_APPLICATION_PREFERENCES,
    brokerProfiles: DEFAULT_APPLICATION_PREFERENCES.brokerProfiles.map(
      profile => ({ ...profile })
    )
  };
  const settingsStorage = {
    getPreferences: vi.fn()
  };

  beforeEach(async () => {
    vi.clearAllMocks();
    settingsStorage.getPreferences.mockResolvedValue(consentPreferences);
    await TestBed.configureTestingModule({
      imports: [BrokersComponent],
      providers: [
        provideRouter([]),
        provideStore({
          brokers: (state = initialBrokersState) => state
        }),
        provideEffects([]),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: { get: () => null } } }
        },
        {
          provide: AUTHENTICATION,
          useValue: {
            state: signal({
              authenticated: true,
              displayName: 'Local user',
              mode: 'local',
              storageScope: { kind: 'local' },
              status: 'authenticated',
              error: null
            })
          }
        },
        { provide: SettingsStorageService, useValue: settingsStorage }
      ]
    }).compileComponents();
  });

  it('renders the read-only safety boundary and empty state', () => {
    const fixture = TestBed.createComponent(BrokersComponent);
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Broker Connections');
    expect(fixture.nativeElement.textContent).toContain('No broker adapters available');
    expect(fixture.nativeElement.textContent).toContain('order execution is not available');
    expect(fixture.nativeElement.textContent).toContain('Explicit consent is required');
    expect(fixture.nativeElement.textContent).toContain('User Settings');
  });

  it('uses the account-scoped saved consent before dispatching broker authorization', async () => {
    settingsStorage.getPreferences.mockResolvedValue({
      ...consentPreferences,
      brokerCredentialStorageConsent: false
    });
    const fixture = TestBed.createComponent(BrokersComponent);
    const component = fixture.componentInstance;
    const dispatch = vi.spyOn(TestBed.inject(Store), 'dispatch');
    const broker = {
      id: 'UPSTOX' as const,
      displayName: 'Upstox',
      authMethod: 'UPSTOX_OAUTH2' as const,
      capabilities: ['ACCOUNT' as const],
      connectionStatus: 'DISCONNECTED' as const,
      connectionMessage: 'No credentials are stored.',
      configurationSaved: false,
      credentialStorageAvailable: true,
      authorizationAvailable: true
    };

    fixture.detectChanges();
    await fixture.whenStable();
    dispatch.mockClear();
    component.connect(broker);
    expect(dispatch).not.toHaveBeenCalled();

    settingsStorage.getPreferences.mockResolvedValue({
      ...consentPreferences,
      brokerCredentialStorageConsent: true
    });
    const consentedFixture = TestBed.createComponent(BrokersComponent);
    const consentedComponent = consentedFixture.componentInstance;
    consentedFixture.detectChanges();
    await consentedFixture.whenStable();
    dispatch.mockClear();
    consentedComponent.connect(broker);
    expect(dispatch).toHaveBeenCalledWith(initiateBrokerConnection({
      broker: 'UPSTOX',
      consentToStoreCredentials: true
    }));
  });
});
