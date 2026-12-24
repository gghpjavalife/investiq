import type { Holding } from '../../portfolio/model/portfolio.models';
import type {
  PublishedEquityScannerListing,
  PublishedEquityScannerRow,
} from '../model/equity-scanner.models';
import {
  findPublishedResearchForHolding,
  portfolioListingForHolding,
} from './portfolio-research.utils';

const listing = (
  ticker: string,
  instrumentKey: string,
  exchange = 'NSE',
): PublishedEquityScannerListing => ({
  ticker,
  instrumentKey,
  exchange,
  sector: null,
  isFno: null,
});

const row = (
  ticker: string,
  instrumentKey: string,
  exchange = 'NSE',
  isin = '',
): PublishedEquityScannerRow => ({
  ...listing(ticker, instrumentKey, exchange),
  price: null,
  dailyChangePct: null,
  oneMonthChangePct: null,
  threeMonthChangePct: null,
  relativeVolume: null,
  rsi14: null,
  positiveChecks: null,
  signalScore: null,
  recommendation: 'NOT EVALUATED',
  horizon: 'Not evaluated',
  fundGrade: '—',
  piotroskiF: null,
  gateReason: 'Research unavailable',
  stage2Passed: null,
  isLocked: null,
  historyBars: null,
  updatedAt: null,
  instrument: { isin, instrument_key: instrumentKey },
  quote: {},
  features: {},
  fundamentals: {},
  decision: {},
  enrichment: {},
  macro: {},
  macroFetchedAt: null,
});

describe('portfolio published research matching', () => {
  it('matches normalized instrument keys before ticker identity', () => {
    const holding: Holding = {
      symbol: 'OLD-TICKER',
      exchange: 'NSE',
      instrumentKey: 'nse_eq:INE551W01018',
      quantity: 1,
      averageCost: 10,
      marketPrice: 12,
    };
    const research = row('UJJIVANSFB', 'NSE_EQ|INE551W01018');

    expect(findPublishedResearchForHolding(holding, null, [research])).toBe(research);
  });

  it('matches by ISIN when the broker instrument key differs', () => {
    const holding: Holding = {
      symbol: 'UJJIVANSFB',
      exchange: 'NSE',
      instrumentKey: 'NSE_EQ|BROKER-ID',
      quantity: 1,
      averageCost: 10,
      marketPrice: 12,
      enrichment: {
        details: { features: { isin: 'INE551W01018' } },
      },
    };
    const research = row('UJJIVANSFB', 'NSE_EQ|INE551W01018', 'NSE', 'INE551W01018');

    expect(findPublishedResearchForHolding(holding, null, [research])).toBe(research);
  });

  it('uses normalized ticker and exchange as the fallback match', () => {
    const holding: Holding = {
      symbol: 'UJJIVANSFB.NS',
      exchange: 'NSE_EQ',
      quantity: 1,
      averageCost: 10,
      marketPrice: 12,
    };
    const research = row('UJJIVANSFB', 'NSE_EQ|INE551W01018');

    expect(findPublishedResearchForHolding(holding, null, [research])).toBe(research);
    expect(
      portfolioListingForHolding(holding, [listing('UJJIVANSFB', 'NSE_EQ|INE551W01018')]),
    ).toEqual(listing('UJJIVANSFB', 'NSE_EQ|INE551W01018'));
  });

  it('joins representative Portfolio symbols to their published listing identity', () => {
    for (const ticker of ['UJJIVANSFB', 'BSE', 'FORCEMOT']) {
      const holding: Holding = {
        symbol: ticker,
        exchange: 'NSE',
        quantity: 1,
        averageCost: 10,
        marketPrice: 12,
      };
      const publishedRow = row(ticker, `NSE_EQ|${ticker}`);

      expect(findPublishedResearchForHolding(holding, null, [publishedRow]))
        .toBe(publishedRow);
    }
  });

  it('does not cross-match a ticker listed on a different exchange', () => {
    const holding: Holding = {
      symbol: 'SHARED',
      exchange: 'BSE',
      quantity: 1,
      averageCost: 10,
      marketPrice: 12,
    };

    expect(findPublishedResearchForHolding(holding, null, [
      row('SHARED', 'NSE_EQ|SHARED'),
    ])).toBeNull();
  });
});
