export default function seedInventory(ctx, input) {
  return ctx.db.insert('inventory', {sku: input.sku, available: input.available});
}
