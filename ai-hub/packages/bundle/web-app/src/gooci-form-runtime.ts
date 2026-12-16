import { createHash } from 'node:crypto'
import { lstatSync, mkdirSync, mkdtempSync } from 'node:fs'
import { join } from 'node:path'
import { DatabaseSync } from 'node:sqlite'
import { answers, formFields, object, requireForm } from './gooci-form-schema.ts'

/** All identity fields come from the renewed workbench lease and the active reviewed release. */
export interface FormScope {
  enterpriseId: string; deploymentId: string; projectId: string; appCode: string
  version: string; user: string; reviewer: string
}

type Row = { id: string; owner: string; values: ReturnType<typeof answers>; state: string; revision: number }
type Event = { actor: string; at: string; action: string; data: unknown }
const hash = (x: unknown) => createHash('sha256').update(JSON.stringify(x)).digest('hex')
function identity(value: string) {
  requireForm(typeof value === 'string' && value.length <= 128 && value.trim() && value.trim() === value && !/\p{Cc}/u.test(value), 403)
}
function key(s: FormScope, schema: unknown) {
  const keys = [s.enterpriseId, s.deploymentId, s.projectId, s.appCode, s.version]
  keys.forEach(identity)
  identity(s.user)
  identity(s.reviewer)
  requireForm(/^[a-f0-9]{64}$/.test(s.version), 403)
  return hash(['form-v1', ...keys, s.reviewer, formFields(schema)])
}

function open(home: string, scope: string) {
  mkdirSync(home, { recursive: true, mode: 0o700 })
  requireForm(lstatSync(home).isDirectory(), 503)
  const file = join(home, `${scope}.sqlite`)
  const stat = lstatSync(file, { throwIfNoEntry: false })
  requireForm(!stat || (stat.isFile() && stat.nlink === 1), 503)
  const db = new DatabaseSync(file)
  try {
    db.exec('CREATE TABLE IF NOT EXISTS events(seq INTEGER PRIMARY KEY, payload TEXT NOT NULL) STRICT')
    return db
  } catch (error) { db.close(); throw error }
}

/** Only accepted transitions are recorded. The journal itself is the audit trail. */
function apply(rows: Map<string, Row>, fields: ReturnType<typeof formFields>, e: Event, reviewer: string) {
  object(e, ['at', 'actor', 'action', 'data'])
  identity(e.actor)
  requireForm(typeof e.at === 'string' && Number.isFinite(Date.parse(e.at)))
  const data = e.data
  object(data, e.action === 'submit' ? ['id', 'values'] : ['id', 'revision', 'action'])
  const { id } = data
  requireForm(typeof id === 'string' && /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/.test(id))
  const old = rows.get(id)
  if (e.action === 'submit') {
    const values = answers(fields, data.values)
    if (old) {
      requireForm(old.owner === e.actor && hash(old.values) === hash(values), 409)
      return false
    }
    requireForm(rows.size < 128, 429)
    rows.set(id, { id, values, owner: e.actor, state: 'pending', revision: 1 })
  } else {
    requireForm(e.action === 'decision' && (data.action === 'approve' || data.action === 'reject'))
    requireForm(e.actor === reviewer && old && old.owner !== e.actor, 403)
    requireForm(old.state === 'pending' && data.revision === old.revision, 409)
    old.state = data.action === 'approve' ? 'approved' : 'rejected'
    old.revision++
  }
  return true
}

/** Called synchronously after the last lease check. No await between reading a revision and committing the event. */
export function formRequest(home: string, s: FormScope, schema: unknown, method: string, path: string, input?: unknown) {
  const scope = key(s, schema)
  const review = s.user === s.reviewer
  const write = method === 'POST' && (path === '/api/submit' || path === '/api/decision')
  requireForm(write || (method === 'GET' && ['/api/form', '/api/export', '/api/capacity'].includes(path)), 404)
  requireForm(review || path === '/api/form' || path === '/api/submit', 403)
  const fields = formFields(schema)
  const start = performance.now()
  const db = open(home, scope)
  try {
    db.exec(write ? 'BEGIN IMMEDIATE' : 'BEGIN')
    const events = db.prepare('SELECT payload FROM events ORDER BY seq LIMIT 257').all()
      .map(row => JSON.parse(String(row.payload)) as Event)
    requireForm(events.length <= 256, 503)
    const rows = new Map<string, Row>()
    for (const e of events) requireForm(apply(rows, fields, e, s.reviewer), 503)
    if (write) {
      const event = { at: new Date().toISOString(), actor: s.user, action: path.slice(5), data: input }
      const inserted = apply(rows, fields, event, s.reviewer)
      if (inserted) db.prepare('INSERT INTO events(payload) VALUES (?)').run(JSON.stringify(event))
      db.exec('COMMIT')
      return { inserted }
    }
    db.exec('COMMIT')
    if (path === '/api/export') return { scope, events, digest: hash([scope, events]) }
    if (path === '/api/capacity') {
      const ms = performance.now() - start
      const rss = process.memoryUsage.rss()
      const bytes = Buffer.byteLength(JSON.stringify(events))
      const signals = [rows.size >= 103 && 'rows', ms >= 100 && 'replay', rss >= 1024 ** 3 && 'rss'].filter(Boolean)
      return { rows: rows.size, limit: 128, events: events.length, bytes, ms, rss, signals,
        recommendation: signals.length ? 'pause-and-review-rollback' : 'observe' }
    }
    return { fields, review, rows: [...rows.values()].filter(r => review || r.owner === s.user) }
  } finally { db.close() }
}

/** Operator-only rehearsal. Verify against a separately retained digest; never restore over a live file. */
export function restoreFormCopy(parent: string, s: FormScope, schema: unknown, snapshot: unknown, expected: string) {
  const scope = key(s, schema)
  requireForm(s.user === s.reviewer, 403)
  object(snapshot, ['scope', 'events', 'digest'])
  const { events } = snapshot
  requireForm(snapshot.scope === scope && Array.isArray(events) && events.length <= 256
    && snapshot.digest === expected && hash([scope, events]) === expected)
  const rows = new Map<string, Row>()
  const fields = formFields(schema)
  for (const e of events) requireForm(apply(rows, fields, e, s.reviewer))
  const home = mkdtempSync(join(parent, 'form-rehearsal-'))
  const db = open(home, scope)
  try {
    db.exec('BEGIN IMMEDIATE')
    const add = db.prepare('INSERT INTO events(payload) VALUES (?)')
    for (const e of events) add.run(JSON.stringify(e))
    db.exec('COMMIT')
    return home
  } finally { db.close() }
}
