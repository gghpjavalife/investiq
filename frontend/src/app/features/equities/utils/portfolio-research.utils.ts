import type { Holding } from '../../portfolio/model/portfolio.models';
import type {
  PublishedEquityScannerListing,
  PublishedEquityScannerRow,
} from '../model/equity-scanner.models';

const recordString = (record: Record<string, unknown> | null | undefined, key: string): string => {
  const value = record?.[key];
  return typeof value === 'string' ? value : '';
};

export const normalizeResearchInstrumentKey = (
  value: string | null | undefined,
): string => value?.trim().toUpperCase().replace(/:/g, '|') ?? '';

export const normalizeResearchTicker = (ticker: string): string =>
  ticker
    .trim()
    .toUpperCase()
    .replace(/^(?:NSE|BSE)(?:_EQ)?[:|]/, '')
    .replace(/\.(NS|BO)$/i, '')
    .replace(/-EQ$/i, '');

export const normalizeResearchExchange = (value: string): string => {
  const normalized = value.trim().toUpperCase().split(/[_:\/|\s]/)[0] ?? '';
  if (normalized.startsWith('NSE')) {
    return 'NSE';
  }
  if (normalized.startsWith('BSE')) {
    return 'BSE';
  }
  return normalized;
};

const holdingInstrumentKey = (holding: Holding): string =>
  normalizeResearchInstrumentKey(holding.instrumentKey) ||
  normalizeResearchInstrumentKey(holding.enrichment?.instrumentKey) ||
  normalizeResearchInstrumentKey(
    recordString(holding.enrichment?.details?.instrument, 'instrument_key'),
  );

const holdingIsins = (holding: Holding): Set<string> => {
  const features = holding.enrichment?.details?.features;
  const instrument = holding.enrichment?.details?.instrument;
  const isins = [
    recordString(instrument, 'isin'),
    recordString(features, 'isin'),
  ]
    .map((isin) => isin.trim().toUpperCase().replace(/[^A-Z0-9]/g, ''))
    .filter(Boolean);
  return new Set(isins);
};

const rowIsins = (row: PublishedEquityScannerRow): Set<string> => {
  const isins = [
    recordString(row.instrument, 'isin'),
    recordString(row.features, 'isin'),
    recordString(row.instrument, 'instrument_key').split('|').pop() ?? '',
    row.instrumentKey.split('|').pop() ?? '',
  ]
    .map((isin) => isin.trim().toUpperCase().replace(/[^A-Z0-9]/g, ''))
    .filter((isin) => /^IN[A-Z0-9]{8,}$/.test(isin));
  return new Set(isins);
};

export const holdingExchange = (holding: Holding): string => {
  const exchange = normalizeResearchExchange(holding.exchange ?? '');
  if (exchange) {
    return exchange;
  }
  const instrumentKey = holdingInstrumentKey(holding);
  return normalizeResearchExchange(instrumentKey.split('|')[0] ?? '');
};

export const portfolioListingForHolding = (
  holding: Holding,
  listings: readonly PublishedEquityScannerListing[],
): PublishedEquityScannerListing | null => {
  const holdingKey = holdingInstrumentKey(holding);
  const keyMatch = listings.find(
    (listing) => normalizeResearchInstrumentKey(listing.instrumentKey) === holdingKey,
  );
  if (keyMatch) {
    return keyMatch;
  }

  const isins = holdingIsins(holding);
  if (isins.size > 0) {
    const isinMatch = listings.find((listing) => {
      const listingIsin = listing.instrumentKey.split('|').pop() ?? '';
      return isins.has(listingIsin.trim().toUpperCase().replace(/[^A-Z0-9]/g, ''));
    });
    if (isinMatch) {
      return isinMatch;
    }
  }

  const ticker = normalizeResearchTicker(holding.symbol);
  if (!ticker) {
    return null;
  }
  const symbolMatches = listings.filter(
    (listing) => normalizeResearchTicker(listing.ticker) === ticker,
  );
  const exchange = holdingExchange(holding);
  if (exchange) {
    return (
      symbolMatches.find(
        (listing) => normalizeResearchExchange(listing.exchange) === exchange,
      ) ?? null
    );
  }
  return symbolMatches.length === 1 ? symbolMatches[0] : null;
};

export const portfolioListingFromHolding = (
  holding: Holding,
): PublishedEquityScannerListing => {
  const ticker = normalizeResearchTicker(holding.symbol) || holding.symbol.trim() || 'UNKNOWN';
  const exchange = holdingExchange(holding) || 'UNKNOWN';
  const isin = [...holdingIsins(holding)][0];
  const instrumentKey =
    holdingInstrumentKey(holding) ||
    `${exchange}_EQ|${isin ?? ticker}`;
  return {
    ticker,
    instrumentKey,
    exchange,
    sector: null,
    isFno: holding.fno ?? null,
  };
};

export const findPublishedResearchForHolding = (
  holding: Holding,
  listing: PublishedEquityScannerListing | null,
  rows: readonly PublishedEquityScannerRow[],
): PublishedEquityScannerRow | null => {
  const instrumentKeys = new Set(
    [
      holding.instrumentKey,
      holding.enrichment?.instrumentKey,
      recordString(holding.enrichment?.details?.instrument, 'instrument_key'),
      listing?.instrumentKey,
    ]
      .map(normalizeResearchInstrumentKey)
      .filter(Boolean),
  );
  const exactMatch = rows.find((row) =>
    instrumentKeys.has(normalizeResearchInstrumentKey(row.instrumentKey)),
  );
  if (exactMatch) {
    return exactMatch;
  }

  const isins = holdingIsins(holding);
  if (isins.size > 0) {
    const isinMatch = rows.find((row) =>
      [...rowIsins(row)].some((isin) => isins.has(isin)),
    );
    if (isinMatch) {
      return isinMatch;
    }
  }

  const ticker = normalizeResearchTicker(holding.symbol);
  const exchange = holdingExchange(holding) || normalizeResearchExchange(listing?.exchange ?? '');
  const tickerMatches = rows.filter(
    (row) => normalizeResearchTicker(row.ticker) === ticker,
  );
  if (exchange) {
    return (
      tickerMatches.find(
        (row) => normalizeResearchExchange(row.exchange) === exchange,
      ) ?? null
    );
  }
  return tickerMatches.length === 1 ? tickerMatches[0] : null;
};
