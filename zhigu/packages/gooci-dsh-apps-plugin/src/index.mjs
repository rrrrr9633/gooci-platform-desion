export function apply(ctx) {
  ctx.on('webserver/index-inject', table => table.push({ kind: 'html', placement: 'head', html: '<link rel="stylesheet" href="/gooci/apps/client.css">' }))
}
