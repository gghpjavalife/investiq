import { Component, input } from '@angular/core';
import { DecimalPipe } from '@angular/common';

export interface AllocationSlice {
  label: string;
  percentage: number;
  color: string;
}

@Component({
  selector: 'app-allocation-chart',
  standalone: true,
  imports: [DecimalPipe],
  template: `
    @if (slices().length > 0) {
      <div class="allocation-chart" role="img" [attr.aria-label]="ariaLabel()">
        @for (slice of slices(); track slice.label) {
          <div class="allocation-row">
            <span class="color" [style.background]="slice.color"></span>
            <span>{{ slice.label }}</span>
            <strong>{{ slice.percentage | number:'1.2-2' }}%</strong>
          </div>
        }
      </div>
    }
  `,
  styles: `
    .allocation-chart { display: grid; gap: .75rem; }
    .allocation-row { display: grid; grid-template-columns: 1rem 1fr auto; gap: .5rem; align-items: center; }
    .color { width: .75rem; height: .75rem; border-radius: 50%; }
  `
})
export class AllocationChartComponent {
  readonly slices = input<AllocationSlice[]>([]);
  readonly ariaLabel = input('Portfolio allocation');
}
