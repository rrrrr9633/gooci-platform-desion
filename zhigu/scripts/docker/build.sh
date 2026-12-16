#!/usr/bin/env bash
# Build/export linux/amd64 with Docker on Linux or macOS (including Apple Silicon).
# The Linux x64 portable archive is built separately.
set -Eeuo pipefail
archive=${1:?Usage: build.sh portable.tar.gz output-directory [image-tag]}
output=${2:?Specify an output directory}
tag=${3:-gooci-dsh:local}
apt_mirror=${APT_MIRROR:-http://deb.debian.org}
source_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd -P)
readme_source=$source_dir/../../docs/docker-deployment.md
die() { echo "$*" >&2; exit 1; }
sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  else
    die 'Install sha256sum or shasum to verify the archive.'
  fi
}
case $(uname -s) in Linux|Darwin) ;; *) die 'Use Docker on Linux or macOS.' ;; esac
[[ -f $readme_source ]] || die 'docs/docker-deployment.md is required to generate the delivery README.md.'
[[ $apt_mirror =~ ^https?://[a-zA-Z0-9.-]+(:[0-9]+)?$ ]] || die 'APT_MIRROR must be an http(s) origin without a path or trailing slash, e.g. http://mirrors.ustc.edu.cn.'
[[ -f $archive && -f $archive.sha256 ]] || { echo 'Portable archive and SHA-256 file required.' >&2; exit 1; }
archive_dir=$(CDPATH= cd -- "$(dirname -- "$archive")" && pwd -P)
archive="$archive_dir/$(basename -- "$archive")"
expected=$(awk 'NF {print $1}' "$archive.sha256")
[[ $expected =~ ^[0-9a-fA-F]{64}$ ]] && [[ $(sha256_file "$archive") == "$(printf '%s' "$expected" | tr 'A-F' 'a-f')" ]] || die 'SHA-256 mismatch.'
command -v docker >/dev/null 2>&1 || die 'Install Docker Desktop on macOS or Docker Engine on Linux first.'
docker_os=$(docker version --format '{{.Server.Os}}') || die 'Cannot connect to Docker. On macOS, start Docker Desktop and wait until its engine is ready.'
[[ $docker_os == linux ]] || die 'The Docker engine must run Linux containers.'
docker buildx version >/dev/null 2>&1 || die 'Docker Buildx is required; it is included in Docker Desktop.'
mkdir -p "$output"
output=$(CDPATH= cd -- "$output" && pwd -P)
stage=$(mktemp -d)
trap 'rm -rf -- "$stage"' EXIT
tar -xzf "$archive" -C "$stage"
cp "$source_dir/Dockerfile" "$source_dir/.dockerignore" "$source_dir/entrypoint" "$source_dir/healthcheck.mjs" "$source_dir/network.mjs" "$stage/"
docker buildx build --platform linux/amd64 --load \
  --build-arg "BASE_IMAGE=${BASE_IMAGE:-debian:bookworm-slim}" \
  --build-arg "APT_MIRROR=$apt_mirror" -t "$tag" "$stage"
[[ $(docker image inspect --format '{{.Os}}/{{.Architecture}}' "$tag") == linux/amd64 ]] || die 'Expected a linux/amd64 image; refusing to export another architecture.'
docker run --rm --platform linux/amd64 --cap-drop ALL --security-opt no-new-privileges=true "$tag" native-check
docker save "$tag" | gzip -1 >"$output/gooci-dsh-image.tar.gz.partial"
mv -- "$output/gooci-dsh-image.tar.gz.partial" "$output/gooci-dsh-image.tar.gz"
printf '%s  gooci-dsh-image.tar.gz\n' "$(sha256_file "$output/gooci-dsh-image.tar.gz")" >"$output/gooci-dsh-image.tar.gz.sha256"
# Classic Docker identifies an image by its config digest; containerd image
# stores may report the manifest/index digest instead. Record both identities
# from this exact single-platform export, without relying on a mutable tag.
config_path=$(tar -xOzf "$output/gooci-dsh-image.tar.gz" manifest.json \
  | grep -oE '"Config"[[:space:]]*:[[:space:]]*"[^"]+"' \
  | sed -E 's/^[^:]+:[[:space:]]*"([^"]+)"$/\1/')
[[ $config_path =~ ^(blobs/sha256/)?[0-9a-f]{64}(\.json)?$ ]] || die 'Expected exactly one image config in the Docker archive.'
config_id="sha256:$(tar -xOzf "$output/gooci-dsh-image.tar.gz" "$config_path" | sha256_file /dev/stdin)"
docker_id=$(docker image inspect --format '{{.Id}}' "$tag")
printf '%s\n' "$config_id" >"$output/image-id.txt"
if [[ $docker_id != "$config_id" ]]; then printf '%s\n' "$docker_id" >>"$output/image-id.txt"; fi
printf '%s\n' "$tag" >"$output/image-tag.txt"
cp "$readme_source" "$output/README.md"
echo "Exported to $output. Before release, validate login, model response and restart persistence in a separate container."
