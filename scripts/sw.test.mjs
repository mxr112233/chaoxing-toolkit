import assert from 'node:assert/strict'
import test from 'node:test'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'

const origin = 'http://127.0.0.1:18081'
const handlers = {}
const deleted = []
runInNewContext(readFileSync(new URL('../frontend/public/sw.js', import.meta.url), 'utf8'), {
  URL,
  self: {
    location: { origin }, clients: { claim() {} },
    addEventListener(name, handler) { handlers[name] = handler },
  },
  caches: {
    keys: async () => ['cx-shell-v1', 'other'],
    delete: async key => deleted.push(key),
    match: async () => 'cached',
  },
})
function intercept(path, mode = 'cors') {
  let result
  handlers.fetch({ request: { url: origin + path, method: 'GET', mode }, respondWith(p) { result = p } })
  return result
}
test('dynamic requests bypass the shell cache', () => {
  for (const path of ['/api/accounts', '/api/jobs/1/events', '/api/settings', '/dynamic']) {
    assert.equal(intercept(path), undefined, path)
  }
  assert.equal(intercept('/api/accounts', 'navigate'), undefined)
})
test('static assets still use the cache', async () => {
  assert.equal(await intercept('/assets/app.js'), 'cached')
})
test('activation removes only obsolete shell caches', async () => {
  let done
  handlers.activate({ waitUntil(p) { done = p } })
  await done
  assert.deepEqual(deleted, ['cx-shell-v1'])
})
