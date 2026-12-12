import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { provideStore } from '@ngrx/store';
import { initialBrokersState } from '../store/brokers.reducer';
import { BrokersComponent } from './brokers.component';

describe('BrokersComponent', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [BrokersComponent],
      providers: [
        provideStore({
          brokers: (state = initialBrokersState) => state
        }),
        provideEffects([])
      ]
    }).compileComponents();
  });

  it('renders the read-only safety boundary and empty state', () => {
    const fixture = TestBed.createComponent(BrokersComponent);
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Broker Connections');
    expect(fixture.nativeElement.textContent).toContain('No broker adapters available');
    expect(fixture.nativeElement.textContent).toContain('No order execution is available');
  });
});
