import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { Store, provideStore } from '@ngrx/store';
import { IntelligenceResponse } from '../model/intelligence.models';
import {
  analyzeIntelligenceFailure,
  analyzeIntelligenceSuccess
} from '../store/intelligence.actions';
import { intelligenceReducer } from '../store/intelligence.reducer';
import { IntelligenceComponent } from './intelligence.component';

const response: IntelligenceResponse = {
  result: {
    analysis: 'The portfolio has mixed performance.',
    assessment: {
      sentiment: 'cautious',
      summary: 'Portfolio performance is mixed.',
      strengths: ['Cash is available'],
      warnings: ['Concentration risk.'],
      suggestions: ['Review exposure.']
    },
    cash_deployment_list: [{
      Ticker: 'RELIANCE',
      Current_Price: 110,
      Entry_Price: 100,
      Target_Price: 120,
      Stop_Loss: 90,
      Risk_Reward_Ratio: 2,
      Holding_Period: '2-6 weeks',
      Entry_Rationale: 'Wait for the entry level',
      Risk_Rationale: 'Exit below the stop',
      Confidence_Score: 80,
      Reasoning: 'Supported by supplied data',
      Sector: 'Energy'
    }]
  },
  provider: 'Python parity fixture',
  model: 'fixture-v1',
  analyzedAt: '2026-11-01T04:30:00Z',
  validationWarnings: ['2 recommendations were excluded.']
};

describe('IntelligenceComponent', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [IntelligenceComponent],
      providers: [
        provideStore({ intelligence: intelligenceReducer }),
        provideEffects([])
      ]
    }).compileComponents();
  });

  it('renders the empty fixture-only state', () => {
    const fixture = TestBed.createComponent(IntelligenceComponent);
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Intelligence');
    expect(fixture.nativeElement.textContent).toContain('No analysis yet');
    expect(fixture.nativeElement.textContent).toContain('No live AI provider');
  });

  it('renders summary, collapsed details, assessment categories, targets, and timestamp', () => {
    const fixture = TestBed.createComponent(IntelligenceComponent);
    TestBed.inject(Store).dispatch(analyzeIntelligenceSuccess({ response }));
    fixture.detectChanges();
    const element = fixture.nativeElement as HTMLElement;

    expect(element.textContent).toContain('Portfolio performance is mixed.');
    expect(element.textContent).toContain('Last AI analysis: 01 Nov 2026 · 10:00:00 IST');
    expect(element.textContent).toContain('Concentration risk.');
    expect(element.textContent).toContain('2 recommendations were excluded.');
    expect(element.textContent).toContain('RELIANCE');
    expect(element.textContent).toContain('80%');
    expect(element.textContent).toContain('Wait for the entry level');
    expect(element.querySelector('details')?.hasAttribute('open')).toBe(false);
    expect(element.textContent).toContain('Detailed portfolio overview');
  });

  it('retains the previous result and marks it stale after a failed request', () => {
    const fixture = TestBed.createComponent(IntelligenceComponent);
    const store = TestBed.inject(Store);
    store.dispatch(analyzeIntelligenceSuccess({ response }));
    store.dispatch(analyzeIntelligenceFailure({ message: 'Fixture unavailable' }));
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Fixture unavailable');
    expect(fixture.nativeElement.textContent).toContain('may be stale');
    expect(fixture.nativeElement.textContent).toContain('Portfolio performance is mixed.');
  });

  it('shows loading after an explicit fixture request', () => {
    const fixture = TestBed.createComponent(IntelligenceComponent);
    fixture.detectChanges();
    const button = fixture.nativeElement.querySelector('button') as HTMLButtonElement;
    button.click();
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Loading...');
  });
});
