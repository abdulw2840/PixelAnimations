# Pixel Animations

Standalone Android configuration app and LSPosed module for carefully tested launcher animation integration.

## Project modules
- `app/` - configuration and diagnostics application.
- `module/` - LSPosed module entry point and isolated hooks.
- `common/` - shared feature flags and module contract.
- `docs/` - compatibility notes, test plans, and recovery procedures.

This repository is currently a source scaffold. Gradle build files and GitHub Actions APK builds will be added after pinning the supported libxposed API and module metadata.
The module must fail safely: unsupported devices or failed hooks must leave normal launcher behavior available.
