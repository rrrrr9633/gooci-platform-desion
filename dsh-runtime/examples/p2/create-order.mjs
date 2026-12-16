// Bind inventory and orders to the same tenant/application/environment before launching.
export default function createOrder(ctx, input) {
  if (!Number.isSafeInteger(input.quantity) || input.quantity <= 0) ctx.fail();
  return ctx.tx(db => {
    const changed = db.decrementIfEnough(
      'inventory',
      [{field: 'id', op: 'EQ', value: input.inventoryId}],
      'available',
      input.quantity
    );
    if (changed !== 1) ctx.fail();
    const order = db.insert('orders', {
      inventory_id: input.inventoryId,
      quantity: input.quantity,
      status: 'created'
    });
    return {orderId: order.id};
  });
}
