(source, checked) => {
  'use strict';
  // checked: the host attests that exactly this source already passed the checks below; only the hardening runs.
  // "@line:column" suffixes are parsed by the host for diagnostics; columns are 1-based.
  const at = (loc) => loc ? ' @' + loc.line + ':' + (loc.column + 1) : '';
  let tree;
  if (!checked) try { tree = acorn.parse(source, {ecmaVersion: 'latest', sourceType: 'module', locations: true}); }
  catch (error) {
    const reason = String(error && error.message || '').replace(/\s*\(\d+:\d+\)$/, '').slice(0, 200);
    throw new Error('[DSH_INVALID_MODULE] Invalid ESM syntax' + at(error && error.loc) + (reason ? ': ' + reason : ''));
  }
  const pending = checked ? [] : [tree];
  while (pending.length) {
    const node = pending.pop();
    if (!node || typeof node !== 'object') continue;
    if (node.type === 'ImportDeclaration' ||
        ((node.type === 'ExportNamedDeclaration' || node.type === 'ExportAllDeclaration') && node.source))
      throw new Error('[DSH_INVALID_MODULE] External modules are not supported' + at(node.loc && node.loc.start));
    if (node.async === true || node.type === 'AwaitExpression' ||
        node.type === 'ImportExpression' || (node.type === 'Identifier' && node.name === 'Promise'))
      throw new Error('[DSH_INVALID_RESULT] Only synchronous business code is supported' + at(node.loc && node.loc.start));
    for (const key of Object.keys(node)) {
      if (key === 'loc') continue;
      const child = node[key];
      if (Array.isArray(child)) {
        for (const value of child) if (value && typeof value === 'object') pending.push(value);
      } else if (child && typeof child === 'object') pending.push(child);
    }
  }
  // No guest code has run yet. Remove alternate computed access to async facilities.
  // js.allow-eval=false also blocks Function/AsyncFunction constructor code generation.
  for (const name of ['Promise', 'queueMicrotask', 'setTimeout', 'setInterval', 'Atomics', 'SharedArrayBuffer'])
    Object.defineProperty(globalThis, name, {value: undefined, writable: false, configurable: false});
  delete globalThis.acorn;
}
