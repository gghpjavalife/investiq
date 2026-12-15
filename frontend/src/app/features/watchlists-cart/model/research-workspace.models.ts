import {
  type PublishedEquityScannerRow,
  type ScannerResult,
} from '../../equities/model/equity-scanner.models';
import { type CalculatedHolding } from '../../portfolio/model/portfolio.models';

export const DEFAULT_WATCHLIST_SYMBOLS = [
  'RELIANCE',
  'HDFCBANK',
  'ICICIBANK',
  'SBIN',
  'TCS',
  'INFY',
  'BHARTIARTL',
  'ITC',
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
  researchSnapshot?: ResearchCartSnapshot;
}

export type ResearchCartSnapshot =
  | { kind: 'published-scanner'; row: PublishedEquityScannerRow }
  | { kind: 'portfolio-holding'; row: CalculatedHolding };

export interface CartAddResult {
  added: number;
  skipped: number;
}

export interface PortfolioThesisCartAction {
  symbol: string;
  action: string;
}

export type PortfolioThesisCartSuggestionStatus =
  'ready' | 'already-in-cart' | 'no-holding' | 'no-safe-quantity' | 'not-actionable';

export interface PortfolioThesisCartSuggestion {
  symbol: string;
  action: string;
  ticker: string | null;
  quantity: number | null;
  holdingQuantity: number | null;
  price: number | null;
  status: PortfolioThesisCartSuggestionStatus;
}
