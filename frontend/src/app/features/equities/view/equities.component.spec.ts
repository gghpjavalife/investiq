import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { provideStore } from '@ngrx/store';
import { provideRouter } from '@angular/router';
import { EquitiesComponent } from './equities.component';
import { equityScannerReducer } from '../store/equity-scanner.reducer';
import { ResearchWorkspaceService } from '../../watchlists-cart/service/research-workspace.service';

describe('EquitiesComponent', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [EquitiesComponent],
      providers: [
        provideStore({ equityScanner: equityScannerReducer }),
        provideEffects([]),
        provideRouter([]),
        {
          provide: ResearchWorkspaceService,
          useValue: {
            addScannerSymbols: vi.fn(),
            addScannerRows: vi.fn()
          }
        }
      ]
    }).compileComponents();
  });

  it('renders the scanner shell and empty state', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Equity Scanner');
    expect(fixture.nativeElement.textContent).toContain('No scanner results');
  });
});
