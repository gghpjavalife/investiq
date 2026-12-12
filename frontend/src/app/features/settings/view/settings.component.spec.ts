import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { SettingsStorageService } from '../service/settings-storage.service';
import { SettingsComponent } from './settings.component';

describe('SettingsComponent', () => {
  const storage = {
    getPreferences: vi.fn(),
    savePreferences: vi.fn()
  };

  beforeEach(async () => {
    vi.clearAllMocks();
    storage.getPreferences.mockResolvedValue({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false
    });
    await TestBed.configureTestingModule({
      imports: [SettingsComponent],
      providers: [
        provideRouter([]),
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

    expect(storage.savePreferences).toHaveBeenCalledWith({
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: true,
      whatsappAlertsEnabled: false
    });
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
});
