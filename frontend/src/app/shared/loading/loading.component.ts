import { Component, input } from '@angular/core';

@Component({
  selector: 'app-loading',
  standalone: true,
  template: '@if (visible()) { <p role="status">Loading...</p> }'
})
export class LoadingComponent {
  readonly visible = input(false);
}
