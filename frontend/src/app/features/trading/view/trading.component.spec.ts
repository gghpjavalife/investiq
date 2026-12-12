import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { provideStore } from '@ngrx/store';
import { TradingComponent } from './trading.component';
import { tradingReducer } from '../store/trading.reducer';

describe('TradingComponent', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [TradingComponent],
      providers: [
        provideStore({ trading: tradingReducer }),
        provideEffects([])
      ]
    }).compileComponents();
  });

  it('renders empty trading state', () => {
    const fixture = TestBed.createComponent(TradingComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Trading Research');
    expect(fixture.nativeElement.textContent).toContain('No trade research');
  });
});
