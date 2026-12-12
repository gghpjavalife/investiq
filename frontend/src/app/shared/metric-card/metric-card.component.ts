import { Component, input } from '@angular/core';
import { MatCardModule } from '@angular/material/card';

@Component({
  selector: 'app-metric-card',
  standalone: true,
  imports: [MatCardModule],
  template: `
    <mat-card>
      <mat-card-title>{{ label() }}</mat-card-title>
      <mat-card-content>{{ value() }}</mat-card-content>
    </mat-card>
  `
})
export class MetricCardComponent {
  readonly label = input.required<string>();
  readonly value = input<string | null>(null);
}
