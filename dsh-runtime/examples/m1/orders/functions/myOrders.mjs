export default function myOrders(ctx) {
  return ctx.db.select('orders', {orderBy: [{field: 'created_at', descending: true}], limit: 20});
}
