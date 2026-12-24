import { DEFAULT_JEV_ELIGIBILITY_SETTINGS } from '../model/equity-scanner.models';
import type { PublishedEquityScannerRow } from '../model/equity-scanner.models';
import {
  EQUITY_JEV_RULE_CONTROLS,
  EquityResearchDetailService,
} from './equity-research-detail.service';
import { friendlyResearchFieldLabel } from './equity-research-display';

describe('friendlyResearchFieldLabel', () => {
  it('removes redundant category prefixes and preserves common financial acronyms', () => {
    expect(friendlyResearchFieldLabel('Financial Data · Current Price')).toBe('Current Price');
    expect(
      friendlyResearchFieldLabel('Default Key Statistics · Trailing Eps', {
        normalizeAcronyms: true,
      }),
    ).toBe('Trailing EPS');
    expect(friendlyResearchFieldLabel('Summary Profile · Sector')).toBe('Sector');
    expect(friendlyResearchFieldLabel('Calendar Events · Ex Dividend Date')).toBe(
      'Ex Dividend Date',
    );
    expect(
      friendlyResearchFieldLabel('Earnings · Is Earnings Date Estimate'),
    ).toBe('Is Earnings Date Estimate');
    expect(
      friendlyResearchFieldLabel('Calendar Events · Earnings · Earnings Average'),
    ).toBe('Earnings Average');
  });

  it('retains the minimum category qualifier for ambiguous field labels', () => {
    const row: PublishedEquityScannerRow = {
      ticker: 'TEST',
      instrumentKey: 'NSE_EQ|TEST',
      exchange: 'NSE',
      sector: null,
      isFno: null,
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
      instrument: { isin: 'INE000000001' },
      quote: {},
      features: {},
      fundamentals: {
        financial_data: { current_price: 51.91, sector: 'Finance' },
        default_key_statistics: { trailing_eps: 5.79 },
        summary_profile: { sector: 'Banking' },
        calendar_events: {
          ex_dividend_date: '2026-07-12',
          earnings: {
            is_earnings_date_estimate: true,
            earnings_average: 24.91,
          },
        },
      },
      decision: {},
      enrichment: {
        news_and_consensus: {
          recent_headlines: [
            {
              title: 'Published news item',
              publisher: 'Exchange',
              published_at: '2026-12-20T10:00:00Z',
            },
          ],
        },
      },
      macro: {},
      macroFetchedAt: null,
    };
    const groups = new EquityResearchDetailService()
      .scannerDetailGroups(
        row,
        DEFAULT_JEV_ELIGIBILITY_SETTINGS,
        EQUITY_JEV_RULE_CONTROLS,
      );
    const fields = groups.find((group) => group.label === 'Fundamentals & outlook')!
      .panels[0].fields;

    expect(fields.map((entry) => entry.label)).toEqual([
      'Current Price',
      'Sector',
      'Trailing EPS',
      'Summary Profile · Sector',
      'Ex Dividend Date',
      'Is Earnings Date Estimate',
      'Earnings Average',
    ]);
    expect(
      groups
        .find((group) => group.label === 'Company & ownership')
        ?.panels[0].fields.map((entry) => entry.label),
    ).toEqual(['Company', 'Ticker', 'Exchange', 'ISIN', 'Instrument key']);
    expect(
      groups
        .find((group) => group.label === 'News & events')
        ?.panels[0].fields.map((entry) => entry.label),
    ).toEqual(['Headline 1', 'Publisher', 'Published']);
    expect(fields[0]).toMatchObject({
      key: 'raw.financial_data.current_price',
      value: '₹51.91',
      help: 'Financial Data · Current Price: reported information; no directional assessment is implied.',
    });
    expect(new Set(fields.map((entry) => entry.label)).size).toBe(fields.length);
  });
});
