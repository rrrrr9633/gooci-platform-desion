import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, rm, readFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { get } from 'node:http'
import { startApp, client } from './helpers.mjs'

test('native browser metadata is public while application documents and APIs require login', { timeout: 45000 }, async () => {
  const home = await mkdtemp(join(tmpdir(), 'gooci-public-metadata-'))
  const password = 'public-metadata-fixture-password'
  let app
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    const guest = client(app), admin = client(app)
    const assets = new Map()
    for (const [path, type] of [
      ['/manifest.webmanifest', 'application/manifest+json'],
      ['/favicon.svg', 'image/svg+xml'],
      ['/favicon-dark.svg', 'image/svg+xml'],
      ['/favicon.ico', 'image/vnd.microsoft.icon'],
      ['/assets/favicon-gooci.svg', 'image/svg+xml'],
    ]) {
      const response = await guest.request(path)
      assert.equal(response.status, 200, response.text)
      assert.equal(response.headers.get('content-type'), type)
      assert.equal(response.headers.get('set-cookie'), null)
      assets.set(path, response.text)
      const head = await guest.request(path, 'HEAD')
      assert.equal(head.status, 200)
      assert.equal(head.headers.get('content-type'), type)
      assert.equal(head.text, '')
      assert.equal((await guest.request(path, 'POST')).status, 401)
      assert.equal((await guest.request(path, 'GET', undefined, { headers: { origin: 'http://evil.example' } })).status, 403)
      const invalidHost = await new Promise((resolve, reject) => {
        get(app.url + path, { headers: { host: 'evil.example' } }, response => { response.resume(); resolve(response.statusCode) }).on('error', reject)
      })
      assert.equal(invalidHost, 403)
    }
    const iconResponse = await fetch(app.url + '/favicon.ico')
    assert.deepEqual(Buffer.from(await iconResponse.arrayBuffer()), await readFile(new URL('../packages/gooci-dsh-ui-plugin/assets/favicon.ico', import.meta.url)))
    const login = await guest.request('/login')
    assert.match(login.text, /rel="icon"[^>]+href="\/favicon\.ico"/)
    assert.match(login.text, /rel="icon"[^>]+href="\/assets\/favicon-gooci\.svg"/)
    const manifest = JSON.parse(assets.get('/manifest.webmanifest'))
    assert.equal(manifest.start_url, './')
    for (const icon of manifest.icons) {
      const url = new URL(icon.src, app.url + '/manifest.webmanifest')
      assert.equal((await guest.request(url.pathname)).status, 200)
    }
    assert.equal((await guest.request('/manifest.webmanifest?from=browser')).status, 200)
    assert.equal((await guest.request('/')).status, 303)
    for (const path of ['/index.html', '/manifest.webmanifest/private', '/favicon.svg/private', '/favicon.ico/private', '/assets/favicon-gooci.svg/private', '/missing.webmanifest', '/api/session/list', '/admin/api/users', '/auth/me', '/gooci/rbac/platform']) {
      assert.equal((await guest.request(path)).status, 401, path)
    }
    assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password })).status, 200)
    for (const [path, content] of assets) {
      const response = await admin.request(path)
      assert.equal(response.status, 200)
      assert.equal(response.text, content, 'Metadata is shared independently of the current account')
    }
    assert.equal((await admin.request('/admin/api/users')).status, 200)
  } finally {
    await app?.close()
    await rm(home, { recursive: true, force: true })
  }
})
