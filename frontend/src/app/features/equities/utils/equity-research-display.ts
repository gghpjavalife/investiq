export const TECHNICAL_DETAIL_FIELDS = [
  ['sma_20', 'SMA 20', 'Current price above average is a positive short-term trend.'],
  ['sma_50', 'SMA 50', 'Current price above average is a positive medium-term trend.'],
  ['sma_200', 'SMA 200', 'Current price above average is a positive long-term trend.'],
  ['ema_21', 'EMA 21', 'Current price above average is a positive recent trend.'],
  ['macd_line', 'MACD line', 'MACD above its signal line indicates positive momentum.'],
  ['macd_signal', 'MACD signal', 'A positive signal-line value supports upward momentum.'],
  ['macd_hist', 'MACD histogram', 'A positive histogram means MACD is above its signal.'],
  ['rsi_14', 'RSI 14', '50–70 is constructive; above 70 or below 40 is weak or extended.'],
  ['bb_upper', 'Bollinger upper', 'Upper 20-day band; context only, not a directional pass.'],
  [
    'bb_lower',
    'Bollinger lower',
    'Price above the lower band indicates it is not below the lower range.',
  ],
  ['bb_width_pct', 'Bollinger width %', 'Band width describes volatility; it is not directional.'],
  ['atr_14', 'ATR 14', 'Average daily price range; risk context, not directional.'],
  ['atr_percentile', 'ATR percentile', 'Relative volatility rank; risk context, not directional.'],
  [
    'squeeze_alert',
    'Bollinger/Keltner squeeze',
    'A squeeze flags volatility compression, not direction.',
  ],
  ['adx_14', 'ADX 14', 'ADX at or above the configured trend threshold indicates trend strength.'],
  [
    'choppiness_14',
    'Choppiness 14',
    'A lower value indicates a more directional rather than choppy regime.',
  ],
  ['mfi_14', 'MFI 14', 'MFI at or above 50 indicates positive volume-weighted momentum.'],
  ['vpt', 'Volume-price trend', 'Positive cumulative volume-price trend is treated as supportive.'],
  [
    'rvol_20',
    'Relative volume 20',
    'At or above 1.0 means volume is at or above its 20-day average.',
  ],
  ['stoch_k', 'Stochastic %K', '20–80 is treated as a constructive, non-extreme range.'],
  ['roc_10', 'Rate of change 10', 'Positive 10-session rate of change indicates upward momentum.'],
  [
    'dist_52w_high_pct',
    'Distance from 52-week high %',
    'Within 10% of the 52-week high indicates relative strength.',
  ],
] as const;

const REDUNDANT_RESEARCH_PREFIXES = new Set([
  'financial data',
  'default key statistics',
  'summary profile',
  'calendar events',
  'earnings',
]);

const RESEARCH_ACRONYMS: Readonly<Record<string, string>> = {
  eps: 'EPS',
  pe: 'PE',
  roe: 'ROE',
  roa: 'ROA',
  ebit: 'EBIT',
  ebitda: 'EBITDA',
  fcf: 'FCF',
  cagr: 'CAGR',
  yoy: 'YoY',
  qoq: 'QoQ',
  pcr: 'PCR',
  rsi: 'RSI',
  adx: 'ADX',
  mfi: 'MFI',
  vwap: 'VWAP',
  sma: 'SMA',
  ema: 'EMA',
  macd: 'MACD',
  atr: 'ATR',
};

export const friendlyResearchFieldLabel = (
  value: string,
  options: { preserveCategoryPrefixes?: boolean; normalizeAcronyms?: boolean } = {},
): string => {
  const parts = value
    .split(/\s*·\s*/)
    .map((part) =>
      part
        .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
        .replace(/[_-]+/g, ' ')
        .replace(/\s+/g, ' ')
        .trim()
        .replace(/^./, (letter) => letter.toLocaleUpperCase())
        .replace(/\b[a-z]+\b/gi, (word) =>
          options.normalizeAcronyms
            ? RESEARCH_ACRONYMS[word.toLocaleLowerCase()] ?? word
            : word,
        ),
    )
    .filter(Boolean);

  if (!options.preserveCategoryPrefixes) {
    while (
      parts.length > 1 &&
      REDUNDANT_RESEARCH_PREFIXES.has(parts[0].toLocaleLowerCase())
    ) {
      parts.shift();
    }
  }

  return parts.join(' · ');
};
