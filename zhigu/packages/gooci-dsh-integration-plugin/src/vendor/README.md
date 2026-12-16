# SHA-256 browser fallback

`sha256.js` bundles the SHA-256 export of `@noble/hashes` 1.8.0 with esbuild 0.28.2 (ES modules, browser platform, tree shaking, no minification). The package's MIT license is retained in `LICENSE.noble-hashes`.

To reproduce from the `@noble/hashes` package directory:

```sh
esbuild --bundle --format=esm --platform=browser --tree-shaking=true --sourcefile=embed-sha256-entry.js --outfile=/path/to/vendor/sha256.js <<'EOF'
export { sha256 } from './esm/sha256.js'
EOF
```

The embed carrier prefers native SubtleCrypto. On HTTP origins without it, this bundle computes the same PKCE S256 challenge; random values still come from browser `crypto.getRandomValues`.
