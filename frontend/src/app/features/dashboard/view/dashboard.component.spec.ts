import { TestBed } from '@angular/core/testing';
import { provideStore } from '@ngrx/store';
import { provideEffects } from '@ngrx/effects';
import { provideRouter } from '@angular/router';
import { DashboardComponent } from './dashboard.component';
import { portfolioReducer } from '../../portfolio/store/portfolio.reducer';

describe('DashboardComponent', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [DashboardComponent],
      providers: [
        provideStore({ portfolio: portfolioReducer }),
        provideEffects([]),
        provideRouter([])
      ]
    }).compileComponents();
  });

  it('renders the dashboard shell', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Portfolio Dashboard');
  });
});
