import { Injectable, signal } from '@angular/core';
import {
  MarketExitEvaluation,
  NotificationHistoryItem
} from '../model/notification.models';

@Injectable({ providedIn: 'root' })
export class NotificationSessionService {
  readonly history = signal<NotificationHistoryItem[]>([]);

  record(evaluation: MarketExitEvaluation): void {
    this.history.update(items => [
      { ...evaluation, occurredAt: new Date().toISOString() },
      ...items
    ]);
  }

  clear(): void {
    this.history.set([]);
  }
}
