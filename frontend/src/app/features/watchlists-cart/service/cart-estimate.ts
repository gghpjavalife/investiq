export interface CartEstimateTerm {
  quantity: number;
  price: number | null;
}

export interface FormattedCartTotals {
  buys: string;
  sells: string;
  net: string;
}

interface DecimalValue {
  coefficient: bigint;
  scale: number;
}

const ZERO: DecimalValue = { coefficient: 0n, scale: 0 };

export function formatCartEstimate(quantity: number, price: number | null): string | null {
  if (price === null || price <= 0) {
    return null;
  }
  const quantityValue = decimalValue(quantity);
  const priceValue = decimalValue(price);
  if (quantityValue === null || priceValue === null) {
    return null;
  }
  return formatTwoDecimals(multiply(absolute(quantityValue), priceValue));
}

export function formatCartTotals(
  terms: readonly CartEstimateTerm[]
): FormattedCartTotals | null {
  let buys = ZERO;
  let sells = ZERO;

  for (const term of terms) {
    if (term.price === null || term.price <= 0) {
      return null;
    }
    const quantity = decimalValue(term.quantity);
    const price = decimalValue(term.price);
    if (quantity === null || price === null) {
      return null;
    }
    const amount = multiply(absolute(quantity), price);
    if (quantity.coefficient > 0n) {
      buys = add(buys, amount);
    } else if (quantity.coefficient < 0n) {
      sells = add(sells, amount);
    }
  }

  return {
    buys: formatTwoDecimals(buys),
    sells: formatTwoDecimals(sells),
    net: formatTwoDecimals(subtract(buys, sells))
  };
}

function decimalValue(value: number): DecimalValue | null {
  if (!Number.isFinite(value)) {
    return null;
  }
  const [mantissa, exponentText] = value.toString().toLowerCase().split('e');
  const exponent = exponentText === undefined ? 0 : Number(exponentText);
  const negative = mantissa.startsWith('-');
  const unsignedMantissa = negative ? mantissa.slice(1) : mantissa;
  const [integer = '0', fraction = ''] = unsignedMantissa.split('.');
  let coefficient = BigInt(`${integer}${fraction}` || '0');
  let scale = fraction.length - exponent;
  if (scale < 0) {
    coefficient *= 10n ** BigInt(-scale);
    scale = 0;
  }
  return {
    coefficient: negative ? -coefficient : coefficient,
    scale
  };
}

function add(left: DecimalValue, right: DecimalValue): DecimalValue {
  const scale = Math.max(left.scale, right.scale);
  return {
    coefficient:
      left.coefficient * powerOfTen(scale - left.scale) +
      right.coefficient * powerOfTen(scale - right.scale),
    scale
  };
}

function subtract(left: DecimalValue, right: DecimalValue): DecimalValue {
  return add(left, { coefficient: -right.coefficient, scale: right.scale });
}

function multiply(left: DecimalValue, right: DecimalValue): DecimalValue {
  return {
    coefficient: left.coefficient * right.coefficient,
    scale: left.scale + right.scale
  };
}

function absolute(value: DecimalValue): DecimalValue {
  return value.coefficient < 0n
    ? { coefficient: -value.coefficient, scale: value.scale }
    : value;
}

function formatTwoDecimals(value: DecimalValue): string {
  const rounded = roundToCents(value);
  const negative = rounded < 0n;
  const digits = (negative ? -rounded : rounded).toString().padStart(3, '0');
  const integer = digits.slice(0, -2).replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  return `${negative ? '-' : ''}${integer}.${digits.slice(-2)}`;
}

function roundToCents(value: DecimalValue): bigint {
  if (value.scale <= 2) {
    return value.coefficient * powerOfTen(2 - value.scale);
  }
  const divisor = powerOfTen(value.scale - 2);
  let rounded = value.coefficient / divisor;
  const remainder = value.coefficient % divisor;
  const remainderMagnitude = remainder < 0n ? -remainder : remainder;
  if (remainderMagnitude * 2n >= divisor) {
    rounded += value.coefficient < 0n ? -1n : 1n;
  }
  return rounded;
}

function powerOfTen(exponent: number): bigint {
  return 10n ** BigInt(exponent);
}
