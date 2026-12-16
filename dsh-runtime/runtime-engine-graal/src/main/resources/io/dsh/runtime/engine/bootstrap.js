(bridge, identityJson, inputJson, maximumResultBytes, sourceName) => {
  "use strict";
  // Capture trusted intrinsics before evaluating the application module.
  const parse = JSON.parse;
  const stringify = JSON.stringify;
  const freeze = Object.freeze;
  const keys = Object.keys;
  const descriptor = Object.getOwnPropertyDescriptor;
  const prototype = Object.getPrototypeOf;
  const objectPrototype = Object.prototype;
  const arrayPrototype = Array.prototype;
  const isArray = Array.isArray;
  const isFiniteNumber = Number.isFinite;
  const apply = Reflect.apply;
  const split = String.prototype.split;
  const lastIndexOf = String.prototype.lastIndexOf;
  const regexExec = RegExp.prototype.exec;
  const ErrorType = Error;
  freeze(objectPrototype);
  freeze(arrayPrototype);
  function freezeJson(value) {
    if (value && typeof value === 'object') {
      for (const key of keys(value)) freezeJson(value[key]);
      freeze(value);
    }
    return value;
  }
  function ensureJson(value, depth, seen) {
    if (depth > 64) throw new ErrorType('[DSH_INVALID_RESULT] JSON depth');
    if (value === null || typeof value === 'string' || typeof value === 'boolean') return;
    if (typeof value === 'number' && isFiniteNumber(value)) return;
    if (typeof value !== 'object') throw new ErrorType('[DSH_INVALID_RESULT] JSON value');
    if (seen.includes(value)) throw new ErrorType('[DSH_INVALID_RESULT] JSON cycle');
    const p = prototype(value);
    if (p !== null && p !== objectPrototype && !(isArray(value) && p === arrayPrototype))
      throw new ErrorType('[DSH_INVALID_RESULT] JSON object');
    seen.push(value);
    for (const key of keys(value)) {
      const d = descriptor(value, key);
      if (!d || !('value' in d)) throw new ErrorType('[DSH_INVALID_RESULT] JSON accessor');
      ensureJson(d.value, depth + 1, seen);
    }
    seen.pop();
  }
  function encode(value) {
    ensureJson(value, 0, []);
    return stringify(value);
  }
  // Advisory only: reports the caller's position in the application module for diagnostics.
  const framePattern = /:(\d+):(\d+)\)?\s*$/;
  function reportLocation() {
    try {
      const stack = new ErrorType().stack;
      if (typeof stack !== 'string') return;
      for (const line of apply(split, stack, ['\n'])) {
        if (apply(lastIndexOf, line, [sourceName + ':']) < 0) continue;
        const match = apply(regexExec, framePattern, [line]);
        if (match) bridge.call('diag.location', stringify({line: +match[1], column: +match[2]}));
        return;
      }
    } catch (_) {}
  }
  let running = false;
  function capability(operation, value) {
    if (!running) {
      try { bridge.call('fail', 'null'); } catch (_) {}
      throw new ErrorType('[DSH_INVALID_RESULT] Data calls must be synchronous');
    }
    let reply;
    try { reply = parse(bridge.call(operation, encode(value))); }
    catch (error) {
      // Even JSON validation errors caught by the guest poison the host transaction.
      try { bridge.call('fail', 'null'); } catch (_) {}
      throw error;
    }
    if (!reply.ok) {
      reportLocation();
      const error = new ErrorType(typeof reply.message === 'string' ? reply.message : 'Data operation failed');
      error.code = reply.code;
      if (reply.entity) error.entity = reply.entity;
      if (reply.field) error.field = reply.field;
      throw error;
    }
    return reply.value;
  }
  // Pure host helpers: callable anywhere, errors are ordinary script errors.
  function helper(operation, value) {
    const reply = parse(bridge.call(operation, stringify(value)));
    if (!reply.ok) throw new ErrorType(reply.message);
    return reply.value;
  }
  const decimal = freeze({
    add: freeze((a, b) => helper('decimal', {op: 'add', a, b})),
    sub: freeze((a, b) => helper('decimal', {op: 'sub', a, b})),
    mul: freeze((a, b) => helper('decimal', {op: 'mul', a, b})),
    div: freeze((a, b, scale, mode) => helper('decimal', {op: 'div', a, b, scale, mode})),
    round: freeze((a, scale, mode) => helper('decimal', {op: 'round', a, scale, mode})),
    cmp: freeze((a, b) => helper('decimal', {op: 'cmp', a, b}))
  });
  const time = freeze({
    now: freeze(() => helper('time', {op: 'now'})),
    today: freeze(() => helper('time', {op: 'today'})),
    toDate: freeze((instant) => helper('time', {op: 'toDate', instant})),
    addDays: freeze((date, days) => helper('time', {op: 'addDays', date, days})),
    addMonths: freeze((date, months) => helper('time', {op: 'addMonths', date, months})),
    diffDays: freeze((from, to) => helper('time', {op: 'diffDays', from, to})),
    startOfDay: freeze((date) => helper('time', {op: 'startOfDay', date})),
    format: freeze((instant, style) => helper('time', {op: 'format', instant, style}))
  });
  const orNull = (value) => value === undefined ? null : value;
  const crypto = freeze({
    hashPassword: freeze((password) => helper('crypto', {op: 'hashPassword', password})),
    verifyPassword: freeze((password, hash) => helper('crypto', {op: 'verifyPassword', password, hash})),
    randomToken: freeze(() => helper('crypto', {op: 'randomToken'})),
    sha256: freeze((value) => helper('crypto', {op: 'sha256', value}))
  });
  const db = freeze({
    select: freeze((entity, query = {}) => capability('db.select', {entity, query})),
    count: freeze((entity, where) => capability('db.count', {entity, where: orNull(where)})),
    aggregate: freeze((entity, spec = {}) => capability('db.aggregate', {entity, aggregate: spec})),
    get: freeze((entity, id) => capability('db.get', {entity, id})),
    insert: freeze((entity, values) => capability('db.insert', {entity, values})),
    update: freeze((entity, values, where) => capability('db.update', {entity, values, where})),
    delete: freeze((entity, where) => capability('db.delete', {entity, where})),
    updateIfVersion: freeze((entity, id, version, values) => capability('db.updateIfVersion', {entity, id, version, values})),
    decrementIfEnough: freeze((entity, where, field, amount) => capability('db.decrementIfEnough', {entity, where, field, amount}))
  });
  function transaction(callback) {
    capability('tx.enter', null);
    try {
      if (typeof callback !== 'function') throw new ErrorType('Expected synchronous callback');
      const value = callback(db);
      if (value !== undefined) encode(value);
      capability('tx.exit', null);
      return value;
    } catch (error) {
      capability('tx.abort', null);
      throw error;
    }
  }
  const ctx = freeze({
    identity: freezeJson(parse(identityJson)),
    log: freeze((value) => { bridge.call('log', encode(value)); }),
    ids: freeze({ uuid: freeze(() => parse(bridge.call('uuid', 'null'))) }),
    db,
    tx: freeze(transaction),
    decimal,
    time,
    crypto,
    // Business failure: rolls back and, when the host supports it, returns code/message to the caller.
    fail: freeze((code, message) => capability('fail', {
      code: code === undefined ? null : code, message: message === undefined ? null : message }))
  });
  const input = freezeJson(parse(inputJson));
  return (entry) => {
    running = true;
    try {
      if (typeof entry !== 'function') throw new ErrorType('[DSH_INVALID_MODULE] Expected default function');
      const value = entry(ctx, input);
      if (value !== null && (typeof value === 'object' || typeof value === 'function') && typeof value.then === 'function')
        throw new ErrorType('[DSH_INVALID_RESULT] Promise and thenable results are forbidden');
      const json = encode(value);
      if (json.length > maximumResultBytes) throw new ErrorType('[DSH_RESULT_LIMIT] Result size');
      return json;
    } finally {
      running = false;
    }
  };
}
