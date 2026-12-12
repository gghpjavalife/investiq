export type NotificationChannel = 'IN_APP' | 'EMAIL' | 'WHATSAPP';
export type NotificationDeliveryStatus =
  | 'LOCAL_ONLY'
  | 'DISABLED'
  | 'NOT_SENT'
  | 'NOT_APPLICABLE';

export interface NotificationChannelConfiguration {
  channel: NotificationChannel;
  status: NotificationDeliveryStatus;
  description: string;
}

export interface NotificationConfiguration {
  channels: NotificationChannelConfiguration[];
}

export interface MarketExitEvaluationRequest {
  ticker: string;
  previousHighWater: number | null;
  lastTradedPrice: number;
  dailyAtr: number;
}

export interface MarketExitEvaluation {
  ticker: string;
  lastTradedPrice: number;
  highWaterPrice: number;
  dailyAtr: number;
  riskBoundary: number;
  alertTriggered: boolean;
  deliveryStatus: NotificationDeliveryStatus;
}

export interface NotificationHistoryItem extends MarketExitEvaluation {
  occurredAt: string;
}
