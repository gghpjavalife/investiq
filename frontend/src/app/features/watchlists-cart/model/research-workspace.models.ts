import { ScannerResult } from '../../equities/model/equity-scanner.models';

export const DEFAULT_WATCHLIST_SYMBOLS = [
  'RELIANCE',
  'HDFCBANK',
  'ICICIBANK',
  'SBIN',
  'TCS',
  'INFY',
  'BHARTIARTL',
  'ITC'
];

export interface ResearchCartItem {
  id: string;
  ticker: string;
  name: string;
  signal: string;
  quantity: number;
  holdingQuantity: number;
  price: number | null;
  currency: string | null;
  snapshot: ScannerResult;
}

export interface CartAddResult {
  added: number;
  skipped: number;
}

export interface PortfolioThesisCartAction {
  symbol: string;
  action: string;
}

export type PortfolioThesisCartSuggestionStatus =
  | 'ready'
  | 'already-in-cart'
  | 'no-holding'
  | 'no-safe-quantity'
  | 'not-actionable';

export interface PortfolioThesisCartSuggestion {
  symbol: string;
  action: string;
  ticker: string | null;
  quantity: number | null;
  holdingQuantity: number | null;
  price: number | null;
  status: PortfolioThesisCartSuggestionStatus;
}
