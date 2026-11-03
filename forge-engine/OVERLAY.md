# Forge overlay (our patches to Forge)

`overlay/java/<package path>` replaces Forge's file with the same package path when we compile
Forge's engine (Gradle `:forge-engine` and `scripts/offline-build.sh`). The Forge submodule itself
is never modified.

`overlay/upstream.sha256` holds the SHA-256 of each **original** Forge file at the moment we
copied and patched it. Both builds stop if the original changed (typically after moving the
submodule to a newer Forge commit).

## When the check fails after a Forge upgrade

1. See what Forge changed: `git -C forge diff <old commit> <new commit> -- <path>`.
2. Copy the new original over the overlay file and re-apply our change (each patch is marked
   `[stack-resolver patch]` in the code), or drop the overlay if Forge merged it upstream.
3. Put the new original's hash in `overlay/upstream.sha256`: `tr -d '\r' < forge/<path> | sha256sum`
   (line endings are ignored, because Git on Windows checks files out with CRLF).
4. Run the tests.

## Current patches

| File | Why | Upstream |
|---|---|---|
| `forge/CardStorageReader.java` | Lazy card loading reads a prebuilt card name index (`cardsfolder.idx`, written at build time by `stackresolver.core.tools.CardNameIndexTool`) instead of parsing all ~34,000 scripts at startup. On the Android emulator the parse took 239 s; reading the index takes ~0.1 s on the JVM. Also `getLookupKeys()`, used for "did you mean" suggestions on misspelled card names, and a cached index for loose script files (`setFileIndexCache`, desktop: parsing the scripts took 165 s on a Windows PC). | To be proposed to Forge as a pull request (the index part). |
