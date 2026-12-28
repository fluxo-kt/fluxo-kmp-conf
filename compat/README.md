# Compatibility Model

This directory is the repo-controlled compatibility source of truth consumed by
verification tasks and generated TestKit fixtures.

Files:

- `matrix.tsv`: one row per consumer build the compatibility suite runs. A version column is a
  claim the suite must execute, so each is applied to the generated consumer
  build: `jdkVersion` and `kotlinLangVersion`/`kotlinApiVersion` centrally in
  `compatRunner` (`-` there means the consumer KGP's default), the tool
  versions by each fixture's build script.
- `linkage-floor.properties`: the oldest KGP, AGP and Gradle whose API the plugin may
  call without a version gate (`checkFloorLinkage`).
- `forbidden-gradle-api.txt`: Gradle API the plugin must not call, with what to use instead; `checkForbiddenGradleApi` reads it.

TSV rules:

- The first non-comment line is the header.
- Lines starting with `#` are comments.
- Keep cells single-line and tab-separated.
- Use `-` for intentionally absent values.

