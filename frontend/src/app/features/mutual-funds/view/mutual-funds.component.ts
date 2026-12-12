import { CurrencyPipe, DecimalPipe } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  OnInit,
  computed,
  inject,
  signal
} from '@angular/core';
import { firstValueFrom } from 'rxjs';
import {
  FormControl,
  FormGroup,
  ReactiveFormsModule,
  Validators
} from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { Store } from '@ngrx/store';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { AUTHENTICATION, PersonalDataScope } from '../../../core/auth/authentication';
import {
  MutualFundHolding,
  MutualFundValuation
} from '../model/mutual-fund.models';
import { MutualFundApiService } from '../service/mutual-fund-api.service';
import { MutualFundStorageService } from '../service/mutual-fund-storage.service';
import {
  clearMutualFundSummary,
  setMutualFundSummary
} from '../store/mutual-funds.actions';
import { selectMutualFundSummary } from '../store/mutual-funds.selectors';

interface MutualFundDisplayRow extends MutualFundHolding {
  valuation: {
    investedValue: number;
    currentValue: number;
    profitLoss: number;
    returnPercentage: number;
  } | null;
}

@Component({
  selector: 'app-mutual-funds',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    CurrencyPipe,
    DecimalPipe,
    ReactiveFormsModule,
    MatButtonModule,
    MatCardModule,
    ErrorMessageComponent,
    LoadingComponent
  ],
  templateUrl: './mutual-funds.component.html',
  styleUrl: './mutual-funds.component.scss'
})
export class MutualFundsComponent implements OnInit {
  private readonly authentication = inject(AUTHENTICATION);
  private readonly store = inject(Store);
  private readonly api = inject(MutualFundApiService);
  private readonly storage = inject(MutualFundStorageService);

  readonly holdings = signal<MutualFundHolding[]>([]);
  readonly valuation = signal<MutualFundValuation | null>(null);
  readonly storageLoading = signal(false);
  readonly storageError = signal<string | null>(null);
  readonly saving = signal(false);
  readonly loading = signal(false);
  readonly error = signal<string | null>(null);
  readonly stale = signal(false);
  readonly summary = this.store.selectSignal(selectMutualFundSummary);
  readonly rows = computed<MutualFundDisplayRow[]>(() => {
    const funds = this.holdings();
    const valued = this.valuation()?.holdings ?? [];
    const valuationMatchesHoldings = valued.length === funds.length
      && valued.every((row, index) => this.matches(row, funds[index]));
    return funds.map((fund, index) => ({
      ...fund,
      valuation: valuationMatchesHoldings && valued[index]
        ? {
            investedValue: valued[index].investedValue,
            currentValue: valued[index].currentValue,
            profitLoss: valued[index].profitLoss,
            returnPercentage: valued[index].returnPercentage
          }
        : null
    }));
  });

  readonly form = new FormGroup({
    fund: new FormControl('', { nonNullable: true, validators: [Validators.required] }),
    units: new FormControl('', { nonNullable: true, validators: [Validators.required] }),
    averageNav: new FormControl('', { nonNullable: true, validators: [Validators.required] }),
    latestNav: new FormControl('', { nonNullable: true, validators: [Validators.required] }),
    folio: new FormControl('', { nonNullable: true }),
    isin: new FormControl('', { nonNullable: true }),
    navDate: new FormControl('', { nonNullable: true })
  });

  ngOnInit(): void {
    void this.loadHoldings();
  }

  async addHolding(): Promise<void> {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    const value = this.form.getRawValue();
    const units = Number(value.units);
    const averageNav = Number(value.averageNav);
    const latestNav = Number(value.latestNav);
    if (![units, averageNav, latestNav].every(Number.isFinite)) {
      this.storageError.set('Enter valid numeric units and NAV values.');
      return;
    }
    const fundName = value.fund.trim();
    if (!fundName) {
      this.storageError.set('Every mutual-fund row must include a fund name.');
      return;
    }
    if (units < 0 || averageNav < 0 || latestNav <= 0) {
      this.storageError.set(
        'The CSV contains invalid units, cost NAV, or latest NAV.'
      );
      return;
    }
    const holding: MutualFundHolding = {
      fund: fundName,
      folio: value.folio,
      isin: value.isin,
      units,
      averageNav,
      latestNav,
      navDate: value.navDate
    };
    await this.persistAndValue([...this.holdings(), holding]);
    if (!this.storageError()) {
      this.form.reset({
        fund: '',
        units: '',
        averageNav: '',
        latestNav: '',
        folio: '',
        isin: '',
        navDate: ''
      });
    }
  }

  async removeHolding(index: number): Promise<void> {
    const next = this.holdings().filter((_, rowIndex) => rowIndex !== index);
    await this.persistAndValue(next);
  }

  private async loadHoldings(): Promise<void> {
    this.storageLoading.set(true);
    this.storageError.set(null);
    this.store.dispatch(clearMutualFundSummary());
    try {
      const holdings = await this.storage.getHoldings();
      this.holdings.set(holdings);
      if (holdings.length > 0) {
        await this.valueHoldings(holdings);
      }
    } catch (error) {
      this.storageError.set(
        error instanceof Error ? error.message : 'Could not load local fund holdings.'
      );
    } finally {
      this.storageLoading.set(false);
    }
  }

  private async persistAndValue(holdings: MutualFundHolding[]): Promise<void> {
    this.saving.set(true);
    this.storageError.set(null);
    try {
      await this.storage.saveHoldings(holdings);
      this.holdings.set(holdings);
      await this.valueHoldings(holdings);
    } catch (error) {
      this.storageError.set(
        error instanceof Error ? error.message : 'Could not save local fund holdings.'
      );
    } finally {
      this.saving.set(false);
    }
  }

  private async valueHoldings(holdings: MutualFundHolding[]): Promise<void> {
    const storageScope = this.authentication.state().storageScope;
    if (storageScope === null) {
      return;
    }
    this.loading.set(true);
    this.error.set(null);
    try {
      const valuation = await firstValueFrom(this.api.value(holdings));
      if (!this.isCurrentScope(storageScope)) {
        return;
      }
      this.valuation.set(valuation);
      this.store.dispatch(setMutualFundSummary({
        summary: {
          investedValue: valuation.investedValue,
          currentValue: valuation.currentValue,
          profitLoss: valuation.profitLoss,
          returnPercentage: valuation.returnPercentage
        }
      }));
      this.stale.set(false);
    } catch (error) {
      this.error.set(
        error instanceof Error ? error.message : 'Could not value mutual-fund holdings.'
      );
      this.stale.set(this.valuation() !== null);
    } finally {
      this.loading.set(false);
    }
  }

  private matches(
    valuation: MutualFundValuation['holdings'][number],
    holding: MutualFundHolding
  ): boolean {
    return valuation.fund === holding.fund
      && valuation.folio === holding.folio
      && valuation.isin === holding.isin
      && valuation.units === holding.units
      && valuation.averageNav === holding.averageNav
      && valuation.latestNav === holding.latestNav
      && valuation.navDate === holding.navDate;
  }

  private isCurrentScope(expected: PersonalDataScope): boolean {
    const state = this.authentication.state();
    const current = state.storageScope;
    if (
      state.status !== 'authenticated'
      || !state.authenticated
      || current === null
      || current.kind !== expected.kind
    ) {
      return false;
    }
    return current.kind === 'local'
      || (expected.kind === 'account' && current.id === expected.id);
  }
}
