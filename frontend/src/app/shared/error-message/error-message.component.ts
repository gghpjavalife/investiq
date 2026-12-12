import { Component, input } from '@angular/core';

@Component({
  selector: 'app-error-message',
  standalone: true,
  template: '@if (message()) { <p role="alert">{{ message() }}</p> }'
})
export class ErrorMessageComponent {
  readonly message = input<string | null>(null);
}
