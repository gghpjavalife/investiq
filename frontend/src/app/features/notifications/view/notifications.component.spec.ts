import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';
import {
  ApplicationPreferences,
  DEFAULT_APPLICATION_PREFERENCES
} from '../../settings/model/application-preferences.models';
import { SettingsStorageService } from '../../settings/service/settings-storage.service';
import {
  MarketExitEvaluation,
  NotificationConfiguration
} from '../model/notification.models';
import { NotificationsApiService } from '../service/notifications-api.service';
import { NotificationsComponent } from './notifications.component';

describe('NotificationsComponent', () => {
  const preferences: ApplicationPreferences = {
    ...DEFAULT_APPLICATION_PREFERENCES,
    inAppMarketExitAlertsEnabled: true,
    emailAlertsEnabled: true,
    whatsappAlertsEnabled: false
  };
  const configuration: NotificationConfiguration = {
    channels: [
      { channel: 'IN_APP', status: 'LOCAL_ONLY', description: 'Session-only.' },
      { channel: 'EMAIL', status: 'DISABLED', description: 'Disabled.' },
      { channel: 'WHATSAPP', status: 'DISABLED', description: 'Disabled.' }
    ]
  };
  const triggeredEvaluation: MarketExitEvaluation = {
    ticker: 'ABC',
    lastTradedPrice: 69,
    highWaterPrice: 100,
    dailyAtr: 10,
    riskBoundary: 70,
    alertTriggered: true,
    deliveryStatus: 'NOT_SENT'
  };
  const api = {
    configuration: vi.fn(),
    evaluateMarketExit: vi.fn()
  };
  const settings = {
    getPreferences: vi.fn()
  };

  beforeEach(async () => {
    vi.clearAllMocks();
    api.configuration.mockReturnValue(of(configuration));
    api.evaluateMarketExit.mockReturnValue(of(triggeredEvaluation));
    settings.getPreferences.mockResolvedValue(preferences);
    await TestBed.configureTestingModule({
      imports: [NotificationsComponent],
      providers: [
        provideRouter([]),
        { provide: NotificationsApiService, useValue: api },
        { provide: SettingsStorageService, useValue: settings }
      ]
    }).compileComponents();
  });

  it('renders disabled delivery and an empty session-only history state', async () => {
    const fixture = TestBed.createComponent(NotificationsComponent);
    fixture.detectChanges();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('EMAIL');
    expect(fixture.nativeElement.textContent).toContain('DISABLED');
    expect(fixture.nativeElement.textContent).toContain('No Market Exit alerts recorded');
    expect(fixture.nativeElement.textContent).toContain('no live data or delivery is enabled');
  });

  it('records triggered alerts in memory without invoking a delivery API', async () => {
    const fixture = TestBed.createComponent(NotificationsComponent);
    const component = fixture.componentInstance;
    fixture.detectChanges();
    await new Promise(resolve => setTimeout(resolve, 0));
    component.form.setValue({
      ticker: 'abc',
      previousHighWater: '100',
      lastTradedPrice: '69',
      dailyAtr: '10'
    });

    await component.evaluateMarketExit();

    expect(api.evaluateMarketExit).toHaveBeenCalledWith({
      ticker: 'ABC',
      previousHighWater: 100,
      lastTradedPrice: 69,
      dailyAtr: 10
    });
    expect(component.history()).toHaveLength(1);
    expect(component.history()[0].deliveryStatus).toBe('NOT_SENT');
    expect(settings.getPreferences).toHaveBeenCalledTimes(1);
  });

  it('shows API failures and preserves stale status after a prior successful load', async () => {
    const fixture = TestBed.createComponent(NotificationsComponent);
    const component = fixture.componentInstance;
    fixture.detectChanges();
    await new Promise(resolve => setTimeout(resolve, 0));
    api.configuration.mockReturnValue(throwError(() => new Error('API unavailable')));

    await component.load();

    expect(component.error()).toContain('API unavailable');
    expect(component.stale()).toBe(true);
    expect(component.configuration()).toEqual(configuration.channels);
  });
});
