import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { provideStore } from '@ngrx/store';
import { RiskComponent } from './risk.component';
import { riskReducer } from '../store/risk.reducer';

describe('RiskComponent', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [RiskComponent],
      providers: [
        provideStore({ risk: riskReducer }),
        provideEffects([])
      ]
    }).compileComponents();
  });

  it('renders empty risk state', () => {
    const fixture = TestBed.createComponent(RiskComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Risk & JEV Guardrails');
    expect(fixture.nativeElement.textContent).toContain('No risk assessment');
  });
});
