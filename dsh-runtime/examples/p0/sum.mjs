export default function sum(ctx, input) {
  if (!Number.isFinite(input.left) || !Number.isFinite(input.right)) {
    throw new Error('Expected two finite numbers');
  }
  return { sum: input.left + input.right };
}
