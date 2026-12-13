import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { provideStore } from '@ngrx/store';
import { initialBrokersState } from '../store/brokers.reducer';
import { initiateBrokerConnection } from '../store/brokers.actions';
import { Store } from '@ngrx/store';
import { ActivatedRoute } from '@angular/router';
import { vi } from 'vitest';
import { BrokersComponent } from './brokers.component';

describe('BrokersComponent', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [BrokersComponent],
      providers: [
        provideStore({
          brokers: (state = initialBrokersState) => state
        }),
        provideEffects([]),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: { get: () => null } } }
        }
      ]
    }).compileComponents();
  });

  it('renders the read-only safety boundary and empty state', () => {
    const fixture = TestBed.createComponent(BrokersComponent);
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Broker Connections');
    expect(fixture.nativeElement.textContent).toContain('No broker adapters available');
    expect(fixture.nativeElement.textContent).toContain('order execution remain unavailable');
    expect(fixture.nativeElement.textContent).toContain('explicitly consent');
  });

  it('requires explicit consent before dispatching broker authorization', () => {
    const fixture = TestBed.createComponent(BrokersComponent);
    const component = fixture.componentInstance;
    const dispatch = vi.spyOn(TestBed.inject(Store), 'dispatch');
    const broker = {
      id: 'UPSTOX' as const,
      displayName: 'Upstox',
      authMethod: 'UPSTOX_OAUTH2' as const,
      capabilities: ['ACCOUNT' as const],
      connectionStatus: 'DISCONNECTED' as const,
      connectionMessage: 'No credentials are stored.'
    };

    component.connect(broker);
    expect(dispatch).not.toHaveBeenCalled();

    component.storageConsent.set(true);
    component.connect(broker);
    expect(dispatch).toHaveBeenCalledWith(initiateBrokerConnection({
      broker: 'UPSTOX',
      consentToStoreCredentials: true
    }));
  });
});
