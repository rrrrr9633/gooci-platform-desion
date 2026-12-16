import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash, webcrypto } from 'node:crypto'
import { pkceChallenge, installRandomUuid } from '../packages/gooci-dsh-integration-plugin/src/embed-crypto.js'

test('PKCE S256 matches RFC 7636 with and without SubtleCrypto', async () => {
  const verifier = 'dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk'
  for (const provider of [webcrypto, {}]) {
    assert.equal(await pkceChallenge(verifier, provider), 'E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM')
    for (const value of ['', 'HTTP 免登', ...[1, 55, 56, 63, 64, 65, 128, 1000].map(n => 'a'.repeat(n))]) {
      assert.equal(await pkceChallenge(value, provider), createHash('sha256').update(value).digest('base64url'))
    }
  }
})

test('HTTP UUID fallback uses browser randomness and preserves native UUID support', () => {
  const provider = { getRandomValues: webcrypto.getRandomValues.bind(webcrypto) }
  installRandomUuid(provider)
  const values = new Set(Array.from({ length: 100 }, () => provider.randomUUID()))
  assert.equal(values.size, 100)
  for (const value of values) assert.match(value, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)
  const native = webcrypto.randomUUID
  installRandomUuid(webcrypto)
  assert.equal(webcrypto.randomUUID, native)
})
