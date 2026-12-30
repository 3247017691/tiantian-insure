/**
 * Exact decimal helpers backed by BigInt, mirroring Java BigDecimal HALF_UP
 * rounding used by the insurance pricing service.
 */

const POW10 = (n) => 10n ** BigInt(n)

export function parseDec(value) {
  if (value && typeof value === 'object' && typeof value.n === 'bigint') return value
  let str = typeof value === 'number' ? String(value) : String(value ?? '0').trim()
  if (!/^[+-]?(\d+\.?\d*|\.\d+)(e[+-]?\d+)?$/i.test(str)) {
    throw new Error(`invalid decimal: ${value}`)
  }
  let sign = 1n
  if (str[0] === '-') {
    sign = -1n
    str = str.slice(1)
  } else if (str[0] === '+') {
    str = str.slice(1)
  }
  let exp = 0
  const eIdx = str.toLowerCase().indexOf('e')
  if (eIdx >= 0) {
    exp = Number(str.slice(eIdx + 1))
    str = str.slice(0, eIdx)
  }
  let [intPart, fracPart = ''] = str.split('.')
  intPart = intPart || '0'
  let digits = (intPart + fracPart).replace(/^0+(?=\d)/, '') || '0'
  let scale = fracPart.length - exp
  if (scale < 0) {
    digits += '0'.repeat(-scale)
    scale = 0
  }
  return { n: sign * BigInt(digits), s: scale }
}

export function addDec(a, b) {
  const da = parseDec(a)
  const db = parseDec(b)
  const scale = Math.max(da.s, db.s)
  const na = da.n * POW10(scale - da.s)
  const nb = db.n * POW10(scale - db.s)
  return { n: na + nb, s: scale }
}

export function mulDec(...values) {
  return values.reduce(
    (acc, value) => {
      const dec = parseDec(value)
      return { n: acc.n * dec.n, s: acc.s + dec.s }
    },
    { n: 1n, s: 0 }
  )
}

export function roundDec(value, scale) {
  const dec = parseDec(value)
  if (dec.s === scale) return { n: dec.n, s: scale }
  if (dec.s < scale) {
    return { n: dec.n * POW10(scale - dec.s), s: scale }
  }
  const divisor = POW10(dec.s - scale)
  const negative = dec.n < 0n
  const abs = negative ? -dec.n : dec.n
  let quotient = abs / divisor
  const remainder = abs % divisor
  if (remainder * 2n >= divisor) quotient += 1n
  return { n: negative ? -quotient : quotient, s: scale }
}

export function decToString(value) {
  const dec = parseDec(value)
  const negative = dec.n < 0n
  const digits = (negative ? -dec.n : dec.n).toString().padStart(dec.s + 1, '0')
  const intPart = dec.s === 0 ? digits : digits.slice(0, digits.length - dec.s) || '0'
  const frac = dec.s ? digits.slice(digits.length - dec.s) : ''
  const sign = negative && (dec.n !== 0n) ? '-' : ''
  return sign + intPart + (frac ? '.' + frac : '')
}

export function scaledString(value, scale) {
  return decToString(roundDec(parseDec(value), scale))
}

export function toNumber(value, scale = 2) {
  return Number(scaledString(value, scale))
}

export function moneyString(value) {
  return scaledString(value, 2)
}

export function factorString(value) {
  return scaledString(value, 6)
}
