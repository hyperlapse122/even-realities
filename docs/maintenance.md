# Maintaining the workspace

Check the [source build](../README.md) first. The build does not read files from the previous repository. Cargo and the native build tools need package registries or a populated local cache. Firmware, extracted research material and optional speech models have their own acquisition policies.

## Verification

Run at the repository root.

```sh
cargo fmt --all -- --check
cargo clippy --locked --workspace --all-targets --no-deps -- -D warnings
cargo test --locked --workspace --no-fail-fast -- --test-threads=2
python3 -m unittest discover -s scripts
python3 -m unittest discover -s knowledge/tools/update/tests
python3 scripts/compatibility.py
python3 scripts/licenses.py
python3 scripts/public-check.py
python3 tools/migration.py
```

Use `bash scripts/emulator/verify.sh` on a host with all required firmware and an active display. The full schema is optional and must stay external. Set ODD_EMULATOR_WIRE_SCHEMA to its absolute path and enable the full-schema-tests feature to include the extended assertions. The license checker flags new Cargo license expressions for review. The public-file scanner covers tracked files and non-ignored new files. Its allowlist requires a reviewed SHA-256 for each binary. Neither check grants redistribution rights.

## Interpreting migration evidence

[files.tsv](migration/files.tsv) is sorted by original path. Each record has the Git blob ID, mode, disposition, destination and reason. The digest in tree.sha256 covers the canonical list of modes, object IDs and paths. A moved file is byte-identical. Rewritten files include historical documents with an explicit provenance header. Merged files share an implementation with another source. Partial rows have outstanding work or lack case-level proof. Exclusions cover retired runtimes and distribution tasks.

[tests.tsv](migration/tests.tsv) records test declarations and source locations. An `each` declaration can expand into multiple cases. Open and partial entries require further work. A ported entry describes the replacement test, independent of its latest run. [expectations.json](migration/parity/expectations.json) preserves setup steps, action order, prerequisite actions, protocol and UI assertions, expected unsupported outcomes and heartbeat exceptions. The old Android and iOS outcome tables describe the source revision only.

`python3 tools/migration.py` checks paths, object IDs and route mappings. Add `--require-complete` for the strict migration gate. It fails while any file is partial or any test remains open or partial. The regular CI inventory check alone is insufficient for release. Check the [latest run record](migration/verification.md) for device evidence.

## Firmware and research

Use [the updater](../knowledge/tools/update/README.md) and the four [versioned manifests](../knowledge/specs/firmware/README.md). Explicit paths take precedence over the cache. Check the digest before opening each asset. Never commit the downloaded image, extracted app, private wire schema or complete run log. The prior verification records are available under [historical](migration/historical). Original app version assumptions are preserved in [the compatibility inventory](../knowledge/compatibility.json).

Use the host [benchmark](emulator/benchmark.md) for repeatable Renode workloads. Keep compiler profile, firmware hashes, board count and clock policy fixed. The speech tools under `tools/providers` are optional. They require macOS speech assets or a separately configured local model server. The [historical ADB contract](../knowledge/docs/protocols/adb-ble-bridge.md) describes a previous application receiver. It is not evidence of a working native receiver.

## Changes to bindings

Pin the same exact UniFFI version in the workspace for both runtime and generator. Regenerate all targets and rerun the independent native consumers. Check that the SDK's normal Cargo dependency tree contains no host engine, UI or test-only dependencies. Use a fresh local Maven version when sharing packages. Only local publication is supported here.
