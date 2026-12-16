export default function (ctx, input) {
  ctx.log({ event: "hello" });
  return {
    message: `Hello ${input.name}`,
    identity: ctx.identity,
    generatedId: ctx.ids.uuid()
  };
}
