# Project conventions

- This is an independent Java project. Do not import, copy or depend on aios-apix.
- Current implementation scope includes P0/P1 plus P2 data resources and the synchronous transaction SDK. Do not expose an unauthenticated public eval endpoint.
- Use the user-authorized remote PostgreSQL at 192.168.0.223:5432/gooci_dsh_apps, the runtime's own database for its control plane and AI-native app data. Never read or write aios_v2026 (the AIOS database); the runtime is isolated from it. Do not install or start local PostgreSQL or PostgreSQL test containers.
- Database tests must use uniquely named `dsh_rt_test_*` schemas and clean up only the schema they created. Control objects belong in `dsh_runtime_control`; business objects belong in generated application schemas (`<tenant>_<app>_<env>`, one per application environment), never `public`. Test roles must also have a unique `dsh_rt_test_*` name and be cleaned only by their owning test.
- Credentials come from environment variables or ignored local configuration. Never commit secrets or log tokens/passwords.
- Target Java 21 (`maven.compiler.release` 21; no Java 22+ language features or APIs); build and run on JDK 21–25. Use Maven and the pinned parent dependencies. Engine/worker code and API/control code have separate process boundaries.
- Keep fail-closed sandbox restrictions. Unsupported sandbox features are failures, not reasons to enable broad host access.
