import { ChangeDetectionStrategy, Component } from '@angular/core';

@Component({
  selector: 'app-explore-coming-soon',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './coming-soon.component.html',
  styleUrl: './coming-soon.component.scss'
})
export class ComingSoonComponent {}
