import { Injectable } from '@angular/core';
import type {
  JevEligibilitySettings,
  JevRuleEnabledKey,
  JevRuleValueKey,
  PublishedEquityScannerRow,
} from '../model/equity-scanner.models';
import {
  friendlyResearchFieldLabel,
  TECHNICAL_DETAIL_FIELDS,
} from './equity-research-display';
import type { GghpDataTableTone } from '../../../shared/gghp-data-table/gghp-data-table.models';

export interface ScannerDetailGroup {
  label: string;
  panels: ScannerDetailPanel[];
}

export interface ScannerDetailPanel {
  label: string;
  summary?: string;
  summaryTone?: GghpDataTableTone;
  fields: ScannerDetailField[];
}

export interface ScannerDetailField {
  key: string;
  label: string;
  value: string;
  tone?: GghpDataTableTone;
  help?: string;
  title?: string;
}

export interface JevRuleControl {
  key: JevRuleValueKey;
  enabledKey: JevRuleEnabledKey;
  label: string;
  help: string;
  step: number;
  integer: boolean;
}

export const TECHNICAL_CHECK_TOTAL = 22;

const JEV_SCREENING_LABELS: Readonly<Record<JevRuleValueKey, string>> = {
  minLastPrice: 'Minimum price',
  maxSpreadPct: 'Maximum bid/ask spread',
  minDailyVolume: 'Minimum daily volume',
  minAdxTrend: 'Minimum ADX',
  maxChoppinessIndex: 'Maximum choppiness',
  minPiotroskiScore: 'Minimum Piotroski score',
  minAltmanZScore: 'Minimum Altman Z-score',
  maxPromoterPledgePct: 'Maximum promoter pledge',
};

export const EQUITY_JEV_RULE_CONTROLS: readonly JevRuleControl[] = [
    {
      key: 'minLastPrice',
      enabledKey: 'enableMinLastPrice',
      label: 'Min price (₹)',
      help: 'Reject stocks priced below this value.',
      step: 0.1,
      integer: false,
    },
    {
      key: 'maxSpreadPct',
      enabledKey: 'enableMaxSpreadPct',
      label: 'Max spread (%)',
      help: 'Reject stocks whose bid/ask spread exceeds this percentage.',
      step: 0.1,
      integer: false,
    },
    {
      key: 'minDailyVolume',
      enabledKey: 'enableMinDailyVolume',
      label: 'Min daily volume',
      help: 'Reject stocks with lower daily trading volume.',
      step: 1,
      integer: true,
    },
    {
      key: 'minAdxTrend',
      enabledKey: 'enableMinAdxTrend',
      label: 'Min ADX trend',
      help: 'Require at least this ADX value for trend strength.',
      step: 0.1,
      integer: false,
    },
    {
      key: 'maxChoppinessIndex',
      enabledKey: 'enableMaxChoppinessIndex',
      label: 'Max choppiness',
      help: 'Reject stocks with a choppiness index above this value.',
      step: 0.1,
      integer: false,
    },
    {
      key: 'minPiotroskiScore',
      enabledKey: 'enableMinPiotroskiScore',
      label: 'Min Piotroski score',
      help: 'Require this minimum Piotroski F-score (0–9).',
      step: 1,
      integer: true,
    },
    {
      key: 'minAltmanZScore',
      enabledKey: 'enableMinAltmanZScore',
      label: 'Min Altman Z-score',
      help: 'Require this minimum Altman Z-score.',
      step: 0.1,
      integer: false,
    },
    {
      key: 'maxPromoterPledgePct',
      enabledKey: 'enableMaxPromoterPledgePct',
      label: 'Max pledge (%)',
      help: 'Reject stocks with promoter pledge above this percentage.',
      step: 0.1,
      integer: false,
    },
  ];

@Injectable({ providedIn: 'root' })
export class EquityResearchDetailService {
  scannerDetailGroups(
    row: PublishedEquityScannerRow,
    jevSettings: JevEligibilitySettings,
    jevRuleControls: readonly JevRuleControl[],
  ): ScannerDetailGroup[] {
    const groups: ScannerDetailGroup[] = [];
    const instrument = row.instrument;
    const quote = row.quote;
    const features = this.scannerFeatures(row);
    const decision = row.decision;
    const classification = this.record(decision['investment_classification']);
    const enrichment = row.enrichment;
    const derivatives = this.record(enrichment['derivatives']);
    const analyst = this.record(enrichment['news_and_consensus']);
    const analystFields = [
      this.detailField(
        'enrichment.news.status',
        'News/analyst status',
        this.firstValue(analyst, ['status']) ?? this.stage3EnrichmentFallback(enrichment),
      ),
      this.detailField('enrichment.news.sector', 'Sector', analyst['sector']),
      this.detailField('enrichment.news.industry', 'Industry', analyst['industry']),
      this.detailField(
        'enrichment.news.recommendation',
        'Recommendation',
        analyst['recommendation_key'],
      ),
      this.detailField('enrichment.news.analyst_count', 'Analyst count', analyst['analyst_count']),
      this.detailField(
        'enrichment.news.target_mean',
        'Average analyst target',
        analyst['target_mean_price'],
      ),
      this.detailField(
        'enrichment.news.target_low',
        'Low analyst target',
        analyst['target_low_price'],
      ),
      this.detailField(
        'enrichment.news.target_high',
        'High analyst target',
        analyst['target_high_price'],
      ),
      this.detailField('enrichment.news.summary', 'Business overview', analyst['business_summary']),
      this.detailField(
        'enrichment.cache.status',
        'Stage 3 cache',
        this.stage3CacheStatus(enrichment),
      ),
      this.detailField(
        'enrichment.cache.fetched_at',
        'Cache fetched at',
        enrichment['fetched_at'],
      ),
    ];
    const company = this.firstValue(instrument, ['name', 'company_name']) ?? row.ticker;
    const segment = this.text(instrument['segment']).toUpperCase();
    const exchange =
      this.text(instrument['exchange']) || row.exchange || (segment === 'BSE_EQ' ? 'BSE' : 'NSE');

    this.addDetailGroup(groups, 'Company & ownership', [
      this.detailPanel('Company and listing', [
        this.detailField('instrument.company', 'Company', company),
        this.detailField('instrument.ticker', 'Ticker', row.ticker),
        this.detailField('instrument.exchange', 'Exchange', exchange),
        this.detailField('instrument.isin', 'ISIN', this.firstValue(instrument, ['isin', 'ISIN'])),
        this.detailField('instrument.key', 'Instrument key', row.instrumentKey),
      ]),
    ]);

    const quoteFields = [
      this.detailField('quote.last_price', 'Last traded price', quote['last_price']),
      this.detailField('quote.open', 'Open', quote['open']),
      this.detailField('quote.high', 'Day high', quote['high']),
      this.detailField('quote.low', 'Day low', quote['low']),
      this.detailField('quote.close', 'Previous close', quote['close']),
      this.detailField('quote.volume', 'Traded volume', quote['volume']),
      this.detailField('quote.vwap', 'VWAP', quote['vwap']),
      this.detailField('quote.spread', 'Bid/ask spread %', quote['bid_ask_spread_pct']),
      this.detailField('quote.locked', 'Circuit locked', quote['is_circuit_locked']),
      this.detailField('quote.lower_circuit', 'Lower circuit limit', quote['lower_circuit_limit']),
      this.detailField('quote.upper_circuit', 'Upper circuit limit', quote['upper_circuit_limit']),
      this.detailField('quote.timestamp', 'Quote time', quote['timestamp']),
    ];
    this.addDetailGroup(groups, 'Live market data', [
      this.detailPanel(
        'Live quote',
        quoteFields.some((field) => field !== null)
          ? quoteFields
          : [this.detailField('quote.status', 'Status', 'Quote not available')],
      ),
    ]);

    const technicalFields = TECHNICAL_DETAIL_FIELDS.map(([key, label, help]) => {
      const value = features[key];
      return this.detailField(
        `features.${key}`,
        label,
        value === null || value === undefined ? 'Unavailable' : value,
        value === null || value === undefined
          ? 'muted'
          : this.technicalDetailTone(key, value, features),
        help,
      );
    });
    const historyReadiness = this.record(features['history_readiness']);
    const unavailableIndicators = this.record(
      historyReadiness['unavailable_indicators'],
    );
    const historyStatus = this.text(historyReadiness['status']);
    const historyMessage = this.text(historyReadiness['message']);
    const unavailableSummary = Object.entries(unavailableIndicators)
      .map(([key, bars]) => {
        const requiredBars = this.finiteNumber(bars);
        return `${friendlyResearchFieldLabel(key)} needs ${requiredBars ?? '—'} bars`;
      })
      .join('; ');
    const barsAvailable = this.finiteNumber(historyReadiness['bars_available']);
    const insufficientHistory = historyStatus === 'INSUFFICIENT_HISTORY';
    const technicalSummary = insufficientHistory
      ? historyMessage || `Technical verdict not rated · ${barsAvailable ?? '—'} bars available.`
      : row.positiveChecks === null
        ? undefined
        : `${row.positiveChecks} positive of ${TECHNICAL_CHECK_TOTAL} checks; unavailable indicators are not counted as positive.`;
    const technicalSummaryTone = insufficientHistory
      ? 'warning'
      : row.positiveChecks === null
        ? undefined
        : row.positiveChecks * 2 > TECHNICAL_CHECK_TOTAL
          ? 'positive'
          : row.positiveChecks * 2 < TECHNICAL_CHECK_TOTAL
            ? 'negative'
            : 'neutral';
    const readinessSummary = unavailableSummary
      ? `${historyMessage ? `${historyMessage} ` : ''}${unavailableSummary}.`
      : historyMessage || (
          historyStatus
            ? `${historyStatus} · ${barsAvailable ?? '—'} bars`
            : null
        );
    const readinessTone = historyStatus === 'READY' ? 'positive' : 'warning';
    this.addDetailGroup(groups, 'Trend & momentum', [
      this.detailPanel(
        'Technical indicators',
        [
          readinessSummary === null
            ? null
            : this.detailField(
                'features.history_readiness',
                'History readiness',
                readinessSummary,
                readinessTone,
                'Indicators are available only after their required trading-bar lookback.',
              ),
          ...technicalFields,
        ],
        technicalSummary,
        technicalSummaryTone,
      ),
    ]);

    const decisionAvailable = Object.keys(decision).length > 0;
    const signalTier =
      this.text(decision['signal_tier']) ||
      (decisionAvailable ? row.recommendation : 'Not available');
    const decisionScore = this.finiteNumber(decision['score']);
    const rejectReasons = this.stringList(decision['reject_reasons']);
    const jevRuleFields = jevRuleControls.map((control) => {
      const threshold = jevSettings[control.key];
      const enabled = jevSettings[control.enabledKey];
      const formattedThreshold = this.formatJevThreshold(control.key, threshold);
      return this.detailField(
        `jev.${control.key}`,
        JEV_SCREENING_LABELS[control.key],
        `${enabled ? 'On' : 'Off'} · ${formattedThreshold}`,
        'neutral',
        'Configured deterministic gatekeeper threshold.',
      );
    });
    this.addDetailGroup(groups, 'Jev screening', [
      this.detailPanel('Jev screening', [
        this.detailField(
          'decision.signal',
          'Decision',
          decisionAvailable
            ? decisionScore === null
              ? signalTier
              : `${signalTier} · ${decisionScore.toFixed(1)}/100`
            : 'Not available',
          decision['passed'] === true
            ? 'positive'
            : decision['passed'] === false
              ? 'negative'
              : 'neutral',
        ),
        ...jevRuleFields,
        this.detailField(
          'decision.reject_reasons',
          'Rejection reasons',
          rejectReasons.length > 0 ? rejectReasons.join('; ') : 'None',
          rejectReasons.length > 0 ? 'negative' : 'positive',
        ),
      ]),
    ]);

    const marketRegimeWarning = classification['market_regime_warning'] === true;
    const niftyPrice = this.firstValue(classification, ['nifty_price']);
    const niftyDma = this.firstValue(classification, ['nifty_dma_200']);
    const broadMarket = marketRegimeWarning
      ? 'Bear Market Regime: Stagger Entries'
      : niftyPrice !== null &&
          niftyPrice !== undefined &&
          niftyDma !== null &&
          niftyDma !== undefined
        ? 'Above Nifty 50 200-DMA'
        : 'Unavailable';
    const missingMetrics = this.stringList(classification['missing_metrics']);
    const failedShort = this.stringList(classification['failed_short']);
    const failedLong = this.stringList(classification['failed_long']);
    this.addDetailGroup(groups, 'Investment classification', [
      this.detailPanel('Investment classification', [
        this.detailField(
          'classification.investment_tag',
          'Automatic investment tag',
          this.firstValue(classification, ['investment_tag']) ?? 'REJECT',
        ),
        this.detailField(
          'classification.pass_short',
          'Short-term gate (3–12 months)',
          classification['pass_short'],
        ),
        this.detailField(
          'classification.pass_long',
          'Long-term gate (3+ years)',
          classification['pass_long'],
        ),
        this.detailField(
          'classification.market_regime',
          'Broad market regime',
          broadMarket,
          marketRegimeWarning ? 'warning' : 'positive',
        ),
        this.detailField('classification.is_lender', 'Lender rules', classification['is_lender']),
        this.detailField(
          'classification.partial_data_warning',
          'Partial data warning',
          classification['partial_data_warning'],
          classification['partial_data_warning'] === true ? 'warning' : 'positive',
        ),
        this.detailField(
          'classification.missing_metrics',
          'Missing expected metrics',
          missingMetrics.length > 0 ? missingMetrics.join(', ') : 'None',
          missingMetrics.length > 0 ? 'warning' : 'positive',
        ),
        this.detailField(
          'classification.failed_short',
          'Short-term failed rules',
          failedShort.length > 0 ? failedShort.join(', ') : 'None',
          failedShort.length > 0 ? 'negative' : 'positive',
        ),
        this.detailField(
          'classification.failed_long',
          'Long-term failed rules',
          failedLong.length > 0 ? failedLong.join(', ') : 'None',
          failedLong.length > 0 ? 'negative' : 'positive',
        ),
      ]),
    ]);

    const analystPanel = this.detailPanel('Analyst outlook', analystFields);
    const fundamentalFields = this.flattenDetailFields(
      row.fundamentals,
      100,
      this.scannerCurrency(row),
    );
    this.addDetailGroup(groups, 'Fundamentals & outlook', [
      this.detailPanel(
        'Fundamentals',
        fundamentalFields.length > 0
          ? fundamentalFields
          : [this.detailField('fundamentals.status', 'Status', 'No cached fundamentals available')],
      ),
      analystPanel,
    ]);

    const headlines = this.recordList(analyst['recent_headlines']);
    const newsPanels: (ScannerDetailPanel | null)[] = [];
    if (headlines.length > 0) {
      newsPanels.push(
        this.detailPanel(
          'Recent news',
          headlines.flatMap((headline, index) => {
            const title = this.firstValue(headline, ['title']);
            if (title === null || title === undefined) {
              return [];
            }
            return [
              this.detailField(`news.${index}.title`, `Headline ${index + 1}`, title),
              this.detailField(
                `news.${index}.publisher`,
                'Publisher',
                headline['publisher'] ?? 'Unknown publisher',
              ),
              this.detailField(
                `news.${index}.published`,
                'Published',
                headline['published_at'] ?? 'Date unavailable',
              ),
            ];
          }),
        ),
      );
    } else {
      newsPanels.push(
        this.detailPanel('Recent news', [
          this.detailField('news.status', 'Status', 'No recent headlines available', 'muted'),
        ]),
      );
    }
    this.addDetailGroup(groups, 'News & events', newsPanels);

    const macroFields = this.flattenDetailFields(row.macro, 20);
    this.addDetailGroup(groups, 'Market context', [
      this.detailPanel(
        'Market context',
        macroFields.length > 0
          ? macroFields
          : [this.detailField('macro.status', 'Status', 'Macro context not available')],
      ),
    ]);

    const optionFields = [
      this.detailField(
        'enrichment.derivatives.status',
        'Options status',
        this.firstValue(derivatives, ['status']) ??
        (row.isFno === false ? 'NOT_FNO' : this.stage3EnrichmentFallback(enrichment)),
      ),
      this.detailField(
        'enrichment.derivatives.is_fno_eligible',
        'F&O eligible',
        derivatives['is_fno_eligible'],
      ),
      this.detailField('enrichment.derivatives.expiry', 'Expiry', derivatives['expiry']),
      this.detailField('enrichment.derivatives.pcr_oi', 'Open-interest PCR', derivatives['pcr_oi']),
      this.detailField(
        'enrichment.derivatives.pcr_volume',
        'Volume PCR',
        derivatives['pcr_volume'],
      ),
      this.detailField(
        'enrichment.derivatives.max_pain',
        'Max pain strike',
        derivatives['max_pain_strike'],
      ),
      this.detailField(
        'enrichment.derivatives.call_oi',
        'Total call open interest',
        derivatives['total_call_oi'],
      ),
      this.detailField(
        'enrichment.derivatives.put_oi',
        'Total put open interest',
        derivatives['total_put_oi'],
      ),
    ];
    const greeks = this.record(derivatives['atm_greeks']);
    optionFields.push(
      ...Object.entries(greeks).map(([name, value]) =>
        this.detailField(
          `enrichment.derivatives.atm_greeks.${name}`,
          `ATM ${friendlyResearchFieldLabel(name)}`,
          value,
        ),
      ),
    );
    this.addDetailGroup(groups, 'Derivatives', [
      this.detailPanel('Derivatives and options', optionFields),
    ]);
    this.addDetailGroup(groups, 'AI research', [
      this.detailPanel('AI thesis', [
        this.detailField(
          'ai.status',
          'Status',
          'Run AI thesis to generate a governed view',
        ),
      ]),
    ]);
    return groups;
  }

private formatJevThreshold(key: JevRuleValueKey, value: number): string {
    if (!Number.isFinite(value)) {
      return 'Unavailable';
    }
    switch (key) {
      case 'minLastPrice':
        return new Intl.NumberFormat('en-IN', {
          style: 'currency',
          currency: 'INR',
          minimumFractionDigits: 2,
          maximumFractionDigits: 2,
        }).format(value);
      case 'maxSpreadPct':
      case 'maxPromoterPledgePct':
        return `${value.toFixed(2)}%`;
      case 'minDailyVolume':
        return `${new Intl.NumberFormat('en-IN', {
          maximumFractionDigits: 0,
        }).format(value)} shares`;
      case 'minAdxTrend':
      case 'maxChoppinessIndex':
        return value.toFixed(1);
      case 'minPiotroskiScore':
        return new Intl.NumberFormat('en-IN', {
          maximumFractionDigits: 0,
        }).format(value);
      case 'minAltmanZScore':
        return value.toFixed(2);
    }
  }

scannerDetailHelp(field: ScannerDetailField): string {
    return (
      field.help ??
      `${field.label}: reported information; no directional assessment is implied.`
    );
  }

private stage3CacheStatus(enrichment: Record<string, unknown>): string {
    if (enrichment['cache_source'] === 'TURSO_CACHE') {
      if (enrichment['cache_fresh'] === true) {
        return 'Fresh cached data';
      }
      if (enrichment['cache_fresh'] === false) {
        return 'Stale cached data';
      }
      return 'Cached data; freshness unavailable';
    }
    switch (enrichment['cache_lookup_status']) {
      case 'UNAVAILABLE':
        return 'Cache lookup unavailable';
      case 'MISSING':
        return 'No cached record';
      case 'INVALID_TIMESTAMP':
        return 'Cached timestamp invalid or in the future';
      case 'INVALID_RECORD':
        return 'Cached record is invalid';
    }
    return this.hasStage3Payload(enrichment)
      ? 'Published enrichment; cache status not reported'
      : 'Cache status not reported';
  }

private stage3EnrichmentFallback(enrichment: Record<string, unknown>): string {
    if (enrichment['cache_source'] === 'TURSO_CACHE') {
      return 'Not present in cached record';
    }
    switch (enrichment['cache_lookup_status']) {
      case 'UNAVAILABLE':
        return 'Cache lookup unavailable';
      case 'MISSING':
        return 'Not enriched in DB yet.';
      case 'INVALID_TIMESTAMP':
        return 'Cached timestamp invalid or in the future';
      case 'INVALID_RECORD':
        return 'Cached record is invalid';
    }
    return 'Cache status not reported';
  }

private hasStage3Payload(enrichment: Record<string, unknown>): boolean {
    const metadata = new Set([
      'cache_fresh',
      'cache_lookup_status',
      'cache_source',
      'fetched_at',
    ]);
    return Object.keys(enrichment).some((key) => !metadata.has(key));
  }

private scannerFeatures(row: PublishedEquityScannerRow): Record<string, unknown> {
    return {
      ...this.record(row.decision['features']),
      ...row.features,
    };
  }

private detailField(
    key: string,
    label: string,
    value: unknown,
    tone?: GghpDataTableTone,
    help?: string,
    title?: string,
  ): ScannerDetailField | null {
    const formatted =
      (label === 'Quote time' || label === 'Published') && typeof value === 'string'
        ? this.formatDetailTime(value)
        : label === 'Cache fetched at' &&
            typeof value === 'number' &&
            Number.isFinite(value)
          ? this.formatEpochDetailTime(value)
        : this.detailScalar(value);
    return formatted === null ? null : { key, label, value: formatted, tone, help, title };
  }

private detailPanel(
    label: string,
    fields: readonly (ScannerDetailField | null)[],
    summary?: string,
    summaryTone?: GghpDataTableTone,
  ): ScannerDetailPanel | null {
    const availableFields = fields.filter((field): field is ScannerDetailField => field !== null);
    return availableFields.length > 0
      ? { label, summary, summaryTone, fields: availableFields }
      : null;
  }

private addDetailGroup(
    groups: ScannerDetailGroup[],
    label: string,
    panels: readonly (ScannerDetailPanel | null)[],
  ): void {
    const availablePanels = panels.filter((panel): panel is ScannerDetailPanel => panel !== null);
    if (availablePanels.length > 0) {
      groups.push({ label, panels: availablePanels });
    }
  }

private record(value: unknown): Record<string, unknown> {
    if (typeof value !== 'object' || value === null || Array.isArray(value)) {
      return {};
    }
    return Object.fromEntries(Object.entries(value));
  }

private firstValue(record: Record<string, unknown>, keys: readonly string[]): unknown {
    for (const key of keys) {
      if (record[key] !== null && record[key] !== undefined) {
        return record[key];
      }
    }
    return null;
  }

private finiteNumber(value: unknown): number | null {
    return typeof value === 'number' && Number.isFinite(value) ? value : null;
  }

private stringList(value: unknown): string[] {
    return Array.isArray(value)
      ? value.filter((item): item is string => typeof item === 'string')
      : [];
  }

private recordList(value: unknown): Record<string, unknown>[] {
    return Array.isArray(value)
      ? value
          .filter(
            (item): item is Record<string, unknown> =>
              typeof item === 'object' && item !== null && !Array.isArray(item),
          )
          .map((item) => this.record(item))
      : [];
  }

private flattenDetailFields(
    value: Record<string, unknown>,
    limit: number,
    currency: string | null = null,
  ): ScannerDetailField[] {
    const fields: ScannerDetailField[] = [];
    const usedLabels = new Set<string>();
    const visit = (item: unknown, path: readonly string[], depth: number): void => {
      if (fields.length >= limit || item === null || item === undefined) {
        return;
      }
      if (typeof item === 'object' && !Array.isArray(item)) {
        if (depth < 2) {
          for (const [key, nested] of Object.entries(item)) {
            visit(nested, [...path, key], depth + 1);
            if (fields.length >= limit) {
              return;
            }
          }
        }
        return;
      }
      if (Array.isArray(item)) {
        return;
      }
      const sourceLabel = path.map((part) => this.detailLabel(part)).join(' · ');
      let label = friendlyResearchFieldLabel(sourceLabel, { normalizeAcronyms: true });
      if (usedLabels.has(label)) {
        for (let suffixLength = 2; suffixLength <= path.length; suffixLength += 1) {
          const qualifiedLabel = friendlyResearchFieldLabel(
            path
              .slice(-suffixLength)
              .map((part) => this.detailLabel(part))
              .join(' · '),
            { preserveCategoryPrefixes: true, normalizeAcronyms: true },
          );
          if (!usedLabels.has(qualifiedLabel)) {
            label = qualifiedLabel;
            break;
          }
        }
      }
      if (usedLabels.has(label)) {
        const qualifiedLabel = friendlyResearchFieldLabel(sourceLabel, {
          preserveCategoryPrefixes: true,
          normalizeAcronyms: true,
        });
        let occurrence = 2;
        label = `${qualifiedLabel} (${occurrence})`;
        while (usedLabels.has(label)) {
          occurrence += 1;
          label = `${qualifiedLabel} (${occurrence})`;
        }
      }
      usedLabels.add(label);
      const key = path.join('.');
      const dateValue = this.formatSourceDetailDateTime(item, key);
      const compactValue =
        dateValue === null
          ? this.compactFundamentalValue(key, sourceLabel, item, currency)
          : null;
      const field = this.detailField(
        `raw.${key}`,
        label,
        dateValue ?? compactValue ?? item,
        undefined,
        `${sourceLabel}: reported information; no directional assessment is implied.`,
        compactValue !== null && String(item) !== compactValue ? String(item) : undefined,
      );
      if (field) {
        fields.push(field);
      }
    };
    for (const [key, item] of Object.entries(value)) {
      visit(item, [key], 0);
      if (fields.length >= limit) {
        break;
      }
    }
    return fields;
  }

private detailLabel(value: string): string {
    return value
      .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
      .replace(/[_-]+/g, ' ')
      .replace(/\s+/g, ' ')
      .trim()
      .toLocaleLowerCase()
      .replace(/\b[a-z]/g, (letter) => letter.toLocaleUpperCase());
  }

private scannerCurrency(row: PublishedEquityScannerRow): string | null {
    const currency = this.text(row.instrument['currency']).trim().toUpperCase();
    if (currency) {
      return currency;
    }

    const exchange = (this.text(row.instrument['exchange']) || row.exchange).toUpperCase();
    if (
      ['NSE', 'BSE'].includes(exchange) ||
      row.instrumentKey.toUpperCase().startsWith('NSE_EQ|') ||
      row.instrumentKey.toUpperCase().startsWith('BSE_EQ|')
    ) {
      return 'INR';
    }
    return null;
  }

private compactFundamentalValue(
    key: string,
    label: string,
    value: unknown,
    currency: string | null,
  ): string | null {
    const numeric =
      typeof value === 'number'
        ? value
        : typeof value === 'string' && value.trim()
          ? Number(value.trim())
          : Number.NaN;
    if (!Number.isFinite(numeric)) {
      return null;
    }

    if (/debt\s*\/?\s*equity|debt.?to.?equity/i.test(`${key} ${label}`)) {
      const ratio = numeric > 20 ? numeric / 100 : numeric;
      return `${new Intl.NumberFormat('en-IN', {
        minimumFractionDigits: 2,
        maximumFractionDigits: 2,
      }).format(ratio)}x`;
    }

    if (
      !currency ||
      !/(?:market.?cap|market capitalization|enterprise.?value|total.?revenue|revenue|sales|turnover|total.?debt|debt|ebitda|cash|cash.?flow|operating.?cash|investing.?cash|financing.?cash|free.?cash|balance|balances|total.?assets|current.?assets|total.?liabilities|current.?liabilities|net.?income|profit|income|cost|expense|capital|valuation|price.?target|current.?price|shares outstanding|book.?value)/i.test(
        `${key} ${label}`,
      )
    ) {
      return null;
    }

    const absolute = Math.abs(numeric);
    let divisor = 1;
    let suffix = '';
    if (currency === 'INR') {
      if (absolute >= 10_000_000) {
        divisor = 10_000_000;
        suffix = 'Cr';
      } else if (absolute >= 100_000) {
        divisor = 100_000;
        suffix = 'L';
      }
    } else if (['USD', 'EUR', 'GBP'].includes(currency)) {
      if (absolute >= 1_000_000_000) {
        divisor = 1_000_000_000;
        suffix = 'B';
      } else if (absolute >= 1_000_000) {
        divisor = 1_000_000;
        suffix = 'M';
      } else if (absolute >= 1_000) {
        divisor = 1_000;
        suffix = 'K';
      }
    }

    const symbols: Record<string, string> = {
      INR: '₹',
      USD: '$',
      EUR: '€',
      GBP: '£',
      JPY: '¥',
    };
    const symbol = symbols[currency] ?? `${currency} `;
    const formatted = new Intl.NumberFormat('en-IN', {
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    }).format(numeric / divisor);
    return `${symbol}${formatted}${suffix}`;
  }

private formatSourceDetailDateTime(value: unknown, key: string): string | null {
    const isTimestampField =
      /(?:timestamp|fetched.?at|updated.?at|created.?at|last.?updated|as.?of|date|time)/i.test(
        key,
      );
    if (typeof value === 'number' && Number.isFinite(value) && isTimestampField) {
      const milliseconds = Math.abs(value) >= 1e12 ? value : value * 1000;
      const date = new Date(milliseconds);
      return Number.isFinite(date.getTime()) ? this.formatDetailTime(date.toISOString()) : null;
    }
    if (typeof value !== 'string') {
      return null;
    }

    const clean = value.trim();
    if (isTimestampField && /^\d{10}(?:\.\d+)?$|^\d{13}$/.test(clean)) {
      const numeric = Number(clean);
      const milliseconds = Math.abs(numeric) >= 1e12 ? numeric : numeric * 1000;
      const date = new Date(milliseconds);
      return Number.isFinite(date.getTime()) ? this.formatDetailTime(date.toISOString()) : null;
    }

    const match = clean.match(/^(\d{4})-(\d{2})-(\d{2})(?:[T\s](.+))?$/);
    if (!match) {
      return null;
    }
    const [, year, month, day, time] = match;
    const dateOnly = new Date(Date.UTC(Number(year), Number(month) - 1, Number(day), 12));
    if (
      dateOnly.getUTCFullYear() !== Number(year) ||
      dateOnly.getUTCMonth() !== Number(month) - 1 ||
      dateOnly.getUTCDate() !== Number(day)
    ) {
      return null;
    }
    if (!time) {
      return new Intl.DateTimeFormat('en-IN', {
        day: '2-digit',
        month: 'short',
        year: 'numeric',
        timeZone: 'UTC',
      }).format(dateOnly);
    }

    const timestampText = time.trim();
    const zonedTime =
      /(?:Z|[+-]\d{2}:?\d{2})$/i.test(timestampText)
        ? timestampText
        : `${timestampText}+05:30`;
    const date = new Date(`${year}-${month}-${day}T${zonedTime}`);
    return Number.isFinite(date.getTime()) ? this.formatDetailTime(date.toISOString()) : null;
  }

private detailScalar(value: unknown): string | null {
    if (value === null || value === undefined) {
      return null;
    }
    if (typeof value === 'boolean') {
      return value ? 'Yes' : 'No';
    }
    if (typeof value === 'number') {
      return Number.isFinite(value) ? this.pythonNumber(value) : 'Unavailable';
    }
    if (typeof value === 'string') {
      const clean = value.trim();
      return clean ? clean.slice(0, 600) : null;
    }
    return null;
  }

private pythonNumber(value: number): string {
    if (value === 0) {
      return '0';
    }

    const absolute = Math.abs(value);
    const exponent = Math.floor(Math.log10(absolute));
    const decimalExponent = 3 - exponent;
    const roundedValue =
      this.exactHalfwayRoundedValue(value, decimalExponent) ?? Number(value.toPrecision(4));
    const roundedAbsolute = Math.abs(roundedValue);

    if (roundedAbsolute >= 10_000 || (roundedAbsolute > 0 && roundedAbsolute < 0.0001)) {
      const [mantissa = '', exponentText = '0'] = roundedValue.toExponential(3).split('e');
      const compactMantissa = mantissa.replace(/(\.\d*?[1-9])0+$/, '$1').replace(/\.0+$/, '');
      const exponentValue = Number(exponentText);
      const sign = exponentValue >= 0 ? '+' : '-';
      return `${compactMantissa}e${sign}${String(Math.abs(exponentValue)).padStart(2, '0')}`;
    }
    return new Intl.NumberFormat('en-IN', {
      useGrouping: true,
      maximumSignificantDigits: 4,
    }).format(roundedValue);
  }

private exactHalfwayRoundedValue(value: number, decimalExponent: number): number | null {
    if (Math.abs(decimalExponent) > 308) {
      return null;
    }

    const view = new DataView(new ArrayBuffer(8));
    view.setFloat64(0, Math.abs(value));
    const bits = view.getBigUint64(0);
    const exponentBits = Number((bits >> 52n) & 0x7ffn);
    const fractionBits = bits & ((1n << 52n) - 1n);
    const significand = exponentBits === 0 ? fractionBits : (1n << 52n) | fractionBits;
    let binaryExponent = (exponentBits === 0 ? 1 : exponentBits) - 1023 - 52;
    let numerator = significand;
    let denominator = 1n;

    if (decimalExponent >= 0) {
      numerator *= 5n ** BigInt(decimalExponent);
      binaryExponent += decimalExponent;
    } else {
      denominator *= 5n ** BigInt(-decimalExponent);
      binaryExponent += decimalExponent;
    }
    if (binaryExponent >= 0) {
      numerator <<= BigInt(binaryExponent);
    } else {
      denominator <<= BigInt(-binaryExponent);
    }

    const lower = numerator / denominator;
    if ((numerator % denominator) * 2n !== denominator) {
      return null;
    }

    const rounded = lower + (lower % 2n === 0n ? 0n : 1n);
    return Math.sign(value) * (Number(rounded) * 10 ** -decimalExponent);
  }

private formatDetailTime(value: string): string {
    const date = new Date(value);
    if (!Number.isFinite(date.getTime())) {
      return value.trim().slice(0, 600);
    }
    const parts = new Intl.DateTimeFormat('en-IN', {
      timeZone: 'Asia/Kolkata',
      day: '2-digit',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      hour12: true,
    }).formatToParts(date);
    const part = (type: Intl.DateTimeFormatPartTypes): string =>
      parts.find((item) => item.type === type)?.value ?? '';
    return `${part('day')} ${part('month')} ${part('year')}, ${part('hour')}:${part('minute')} ${part('dayPeriod').toUpperCase()} IST`;
  }

private formatEpochDetailTime(value: number): string {
    const date = new Date(value * 1000);
    return Number.isFinite(date.getTime())
      ? this.formatDetailTime(date.toISOString())
      : this.detailScalar(value) ?? 'Unavailable';
  }

private technicalDetailTone(
    key: string,
    value: unknown,
    features: Record<string, unknown>,
  ): GghpDataTableTone {
    const currentValue = this.finiteNumber(value);
    if (currentValue === null) {
      return 'muted';
    }
    const price = this.finiteNumber(features['last_price']);
    const macdSignal = this.finiteNumber(features['macd_signal']);
    if (['sma_20', 'sma_50', 'sma_200', 'ema_21'].includes(key)) {
      return price !== null && price > currentValue ? 'positive' : 'negative';
    }
    if (key === 'macd_line') {
      const line = this.finiteNumber(features['macd_line']);
      return macdSignal === null || line === null
        ? 'neutral'
        : line > macdSignal
          ? 'positive'
          : 'negative';
    }
    if (['macd_signal', 'macd_hist', 'vpt', 'roc_10'].includes(key)) {
      return currentValue > 0 ? 'positive' : 'negative';
    }
    if (key === 'rsi_14') {
      return currentValue >= 50 && currentValue <= 70
        ? 'positive'
        : currentValue > 70 || currentValue < 40
          ? 'negative'
          : 'neutral';
    }
    if (key === 'bb_lower') {
      return price !== null && price >= currentValue ? 'positive' : 'negative';
    }
    if (key === 'mfi_14') {
      return currentValue >= 50 ? 'positive' : 'negative';
    }
    if (key === 'rvol_20') {
      return currentValue >= 1 ? 'positive' : 'negative';
    }
    if (key === 'stoch_k') {
      return currentValue >= 20 && currentValue <= 80 ? 'positive' : 'neutral';
    }
    if (key === 'dist_52w_high_pct') {
      return currentValue >= -10 ? 'positive' : 'negative';
    }
    return 'neutral';
  }

private text(value: unknown): string {
    return typeof value === 'string' ? value : '';
  }
}
