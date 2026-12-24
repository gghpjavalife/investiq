import { Component, Input } from '@angular/core';
import {
  ScannerDetailField,
  ScannerDetailGroup,
} from '../utils/equity-research-detail.service';

@Component({
  selector: 'app-equity-research-details',
  standalone: true,
  templateUrl: './equity-research-details.component.html',
  styleUrl: './equity-research-details.component.scss',
})
export class EquityResearchDetailsComponent {
  @Input() groups: readonly ScannerDetailGroup[] = [];

  detailHelp(field: ScannerDetailField): string {
    return field.help
      ?? `${field.label}: reported information; no directional assessment is implied.`;
  }
}
