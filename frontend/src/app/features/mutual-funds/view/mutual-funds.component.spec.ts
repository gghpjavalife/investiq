import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Store, provideStore } from '@ngrx/store';
import { Observable, Subject, of, throwError } from 'rxjs';
import { vi } from 'vitest';
import {
  AUTHENTICATION,
  AuthenticationState
} from '../../../core/auth/authentication';
import {
  MutualFundHolding,
  MutualFundValuation
} from '../model/mutual-fund.models';
import { MutualFundApiService } from '../service/mutual-fund-api.service';
import { MutualFundStorageService } from '../service/mutual-fund-storage.service';
import { setMutualFundSummary } from '../store/mutual-funds.actions';
import { mutualFundsReducer } from '../store/mutual-funds.reducer';
import { MutualFundsComponent } from './mutual-funds.component';

const holding: MutualFundHolding = {
  fund: 'Index fund',
  folio: '',
  isin: '',
  units: 2,
  averageNav: 100,
  latestNav: 110,
  navDate: ''
};

const valuation: MutualFundValuation = {
  investedValue: 200,
  currentValue: 220,
  profitLoss: 20,
  returnPercentage: 10,
  holdings: [{
    ...holding,
    investedValue: 200,
    currentValue: 220,
    profitLoss: 20,
    returnPercentage: 10
  }]
};

describe('MutualFundsComponent', () => {
  let storage: {
    getHoldings: ReturnType<typeof vi.fn>;
    saveHoldings: ReturnType<typeof vi.fn>;
  };
  let api: {
    value: ReturnType<typeof vi.fn>;
  };

  beforeEach(async () => {
    storage = {
      getHoldings: vi.fn().mockResolvedValue([]),
      saveHoldings: vi.fn().mockResolvedValue('holdings')
    };
    api = {
      value: vi.fn().mockReturnValue(of(valuation))
    };
    await TestBed.configureTestingModule({
      imports: [MutualFundsComponent],
      providers: [
        provideStore({ mutualFunds: mutualFundsReducer }),
        {
          provide: AUTHENTICATION,
          useValue: {
            state: signal<AuthenticationState>({
              authenticated: true,
              displayName: 'Local user',
              mode: 'local',
              storageScope: { kind: 'local' },
              status: 'authenticated',
              error: null
            }),
            initialize: async () => undefined
          }
        },
        { provide: MutualFundStorageService, useValue: storage },
        { provide: MutualFundApiService, useValue: api }
      ]
    }).compileComponents();
  });

  it('renders the empty local holdings state', async () => {
    const fixture = TestBed.createComponent(MutualFundsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('No mutual-fund holdings saved');
    expect(fixture.nativeElement.textContent).toContain('saved in this browser');
  });

  it('renders the fund table and valuation summary', async () => {
    storage.getHoldings.mockResolvedValue([holding]);
    const fixture = TestBed.createComponent(MutualFundsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    const element = fixture.nativeElement as HTMLElement;
    expect(element.textContent).toContain('Invested value');
    expect(element.textContent).toContain('Current value');
    expect(element.textContent).toContain('P&L');
    expect(element.textContent).toContain('Return');
    expect(element.textContent).toContain('Index fund');
    expect(element.textContent).toContain('10.00%');
    expect(element.querySelector('caption')?.textContent)
      .toContain('Personal mutual-fund holdings');
  });

  it('persists new holdings locally and publishes only the shared summary', async () => {
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    const fixture = TestBed.createComponent(MutualFundsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.componentInstance.form.setValue({
      fund: ' Index fund ',
      folio: '',
      isin: '',
      units: '2',
      averageNav: '100',
      latestNav: '110',
      navDate: ''
    });

    await fixture.componentInstance.addHolding();
    fixture.detectChanges();

    expect(storage.saveHoldings).toHaveBeenCalledWith([holding]);
    expect(api.value).toHaveBeenCalledWith([holding]);
    expect(dispatch).toHaveBeenCalledWith(setMutualFundSummary({
      summary: {
        investedValue: 200,
        currentValue: 220,
        profitLoss: 20,
        returnPercentage: 10
      }
    }));
    expect(fixture.nativeElement.textContent).toContain('Index fund');
  });

  it('shows loading while the API valuation is pending', async () => {
    storage.getHoldings.mockResolvedValue([holding]);
    const pending = new Subject<MutualFundValuation>();
    api.value.mockReturnValue(pending as Observable<MutualFundValuation>);
    const fixture = TestBed.createComponent(MutualFundsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Loading...');

    pending.next(valuation);
    pending.complete();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('220.00');
  });

  it('shows the error and stale warning after a later valuation failure', async () => {
    storage.getHoldings.mockResolvedValue([holding]);
    api.value
      .mockReturnValueOnce(of(valuation))
      .mockReturnValueOnce(throwError(() => new Error('Valuation unavailable')));
    const fixture = TestBed.createComponent(MutualFundsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));

    await fixture.componentInstance.removeHolding(0);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Valuation unavailable');
    expect(fixture.nativeElement.textContent).toContain('may be stale');
  });
});
