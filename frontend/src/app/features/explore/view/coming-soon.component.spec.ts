import { TestBed } from '@angular/core/testing';
import { ComingSoonComponent } from './coming-soon.component';

describe('ComingSoonComponent', () => {
  it('shows the reference workspace status', async () => {
    await TestBed.configureTestingModule({
      imports: [ComingSoonComponent]
    }).compileComponents();

    const fixture = TestBed.createComponent(ComingSoonComponent);
    fixture.detectChanges();

    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[role="status"]')
        ?.textContent
    ).toContain('Coming soon.');
  });
});
