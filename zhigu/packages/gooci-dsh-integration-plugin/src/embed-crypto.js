import { sha256 } from './vendor/sha256.js'

/** PKCE remains S256 when SubtleCrypto is unavailable on an HTTP origin. */
export async function pkceChallenge(verifier, provider = globalThis.crypto) {
  const input = new TextEncoder().encode(verifier)
  const digest = provider.subtle
    ? new Uint8Array(await provider.subtle.digest('SHA-256', input))
    : sha256(input)
  return btoa(String.fromCharCode(...digest)).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '')
}

/** Keep the native DSH UI usable in this iframe without changing upstream code. */
export function installRandomUuid(provider = globalThis.crypto) {
  if (provider.randomUUID) return
  Object.defineProperty(provider, 'randomUUID', { configurable: true, value() {
    const bytes = provider.getRandomValues(new Uint8Array(16))
    bytes[6] = (bytes[6] & 15) | 64
    bytes[8] = (bytes[8] & 63) | 128
    const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')
    return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
  } })
}
