# 镜像模板

```bash
docker buildx build --platform linux/amd64 --load \
  -f deploy/Dockerfile.worker -t dsh-js-worker:0.1.0 .
docker buildx build --platform linux/amd64 --load \
  -f deploy/Dockerfile.api -t dsh-runtime-api:0.1.0 .
```

基础镜像来自 Docker Official Images，固定 manifest digest。Worker 当前只支持 Linux amd64，构建阶段拒绝其他架构。API 独立打包，不携带 GraalJS。仓库 `.dockerignore` 排除本地密钥、凭据、缓存与已有产物；密钥只能在 API 运行时以只读文件提供，Worker 不挂载数据库或 API 凭据。

Worker 运行示例：

```bash
docker run --rm -i --network none --read-only \
  --user 10001:10001 --cap-drop ALL --security-opt no-new-privileges:true \
  --cpus 2 --memory 1g --memory-swap 1g --pids-limit 128 \
  --tmpfs /tmp:rw,nosuid,nodev,exec,size=256m,mode=1777 \
  --mount "type=bind,src=$PWD/examples/p0,dst=/artifacts,readonly" \
  dsh-js-worker:0.1.0 \
  --tenant tenant-demo --app app-demo --environment dev \
  --module /artifacts/sum.mjs <<'JSON'
{"input":{"left":20,"right":22}}
JSON
```

GraalJS 原生 isolate 初次需要解包并加载动态库，所以 `/tmp` 是独立可执行 tmpfs。rootfs 仍只读。上线前可以改成镜像构建时预提取原生资源；不能直接把 tmpfs 改成 noexec 后忽略启动错误。

上述模板的基础镜像标签与 digest 已通过官方仓库 API 核对。指定远程服务器无法访问 Docker Hub，因此本轮实际容器验收使用其已缓存的 Debian 基础镜像，加官方校验过的 Temurin JDK 25 和 Linux Worker JAR；**这两份生产模板未在本轮端到端构建验证**。实际镜像与复现步骤见 [P0 Linux 验证](../runtime-worker/validation/VALIDATION.md)。

这里没有常驻任务调度器或容器池，预热 Worker 池属于 M4。单次 Worker 的输入读取、冷启动、执行与退出都需要可信调度器给出总截止时间，并在超时后强制终止容器。
