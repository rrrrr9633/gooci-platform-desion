export default function createOrder(ctx, input) {
  if (!Number.isSafeInteger(input.quantity) || input.quantity <= 0) ctx.fail('INVALID_QUANTITY', '数量必须是正整数');
  const changed = ctx.db.decrementIfEnough('inventory', [{field: 'sku', op: 'EQ', value: input.sku}], 'available', input.quantity);
  if (changed !== 1) ctx.fail('INSUFFICIENT_STOCK', '库存不足');
  const order = ctx.db.insert('orders', {sku: input.sku, quantity: input.quantity, status: 'created'});
  ctx.log({orderId: order.id});
  return {orderId: order.id};
}
