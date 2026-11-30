#!/usr/bin/env bash
# Whether VERSION is already published, per repository. Bash, not Bun: runners ship bash and curl,
# and installing a runtime in every release for a few probes adds a step that can fail.
#
# A probe answer is trusted only when it is decisive: 200 (present) or 400/404 (absent). Temporary
# answers (no connection, 429, 5xx) are retried by curl itself (--retry honours Retry-After and
# backs off); Maven Central answers bursts with 429, and one such answer once failed a whole
# release before anything was published. An answer still undecided after the retries fails the
# step: guessing "absent" re-uploads a version Central and the Portal never accept twice, and
# guessing "present" skips a publish that never happened.
set -euo pipefail

fail() {
  echo "::error::$*"
  exit 1
}

[[ -n "${VERSION:-}" ]] || fail "published-state: input 'version' is empty"
# Accept a tag name (v1.2.3) as well, so a workflow can pass github.ref_name directly.
VERSION="${VERSION#v}"

status() {
  curl -sS -o /dev/null -w '%{http_code}' --retry 5 --retry-connrefused --retry-max-time 300 \
    --max-time 60 "$1" || true
}

# Sets PUBLISHED for one repository: all present (or no coordinates) => true, none => false;
# a mix means still propagating, so fail rather than publish twice. Runs in the main shell
# (no command substitution), so fail() stops the script.
PUBLISHED=""
probe_repo() {
  local repo="$1" url code found=0
  shift
  for url in "$@"; do
    code="$(status "${url}")"
    case "${code}" in
      200) found=$((found + 1)) ;;
      # The Portal's plugin page answers 400, not 404, for a version it does not have.
      400 | 404) ;;
      *) fail "published-state: ${url} answered ${code} after retries; cannot tell whether ${VERSION} is published" ;;
    esac
  done
  if [[ $# -eq 0 || "${found}" -eq $# ]]; then
    # No coordinates of a kind means nothing to publish there: report it as done.
    PUBLISHED=true
  elif [[ "${found}" -eq 0 ]]; then
    PUBLISHED=false
  else
    fail "published-state: ${repo} has ${found} of $# artifacts for ${VERSION} (still propagating); rerun later"
  fi
}

central_urls() {
  local coord group artifact
  while IFS= read -r coord; do
    coord="${coord//[[:space:]]/}"
    [[ -n "${coord}" ]] || continue
    group="${coord%%:*}"
    artifact="${coord#*:}"
    echo "https://repo1.maven.org/maven2/${group//.//}/${artifact}/${VERSION}/${artifact}-${VERSION}.pom"
  done <<< "${CENTRAL:-}"
}

portal_urls() {
  local id
  while IFS= read -r id; do
    id="${id//[[:space:]]/}"
    [[ -n "${id}" ]] || continue
    # The plugin page, not the Portal's m2: m2 redirects a missing file to Maven Central, where a
    # plugin marker published there too would read as "on the Portal".
    echo "https://plugins.gradle.org/plugin/${id}/${VERSION}"
  done <<< "${PORTAL:-}"
}

# A read loop, not mapfile: macOS ships bash 3.2, and the script must also run locally.
central=() portal=()
while IFS= read -r url; do central+=("${url}"); done < <(central_urls)
while IFS= read -r url; do portal+=("${url}"); done < <(portal_urls)
probe_repo "Maven Central" ${central[@]+"${central[@]}"}
central_published="${PUBLISHED}"
probe_repo "Gradle Plugin Portal" ${portal[@]+"${portal[@]}"}
portal_published="${PUBLISHED}"

echo "central_published=${central_published}" >> "${GITHUB_OUTPUT:-/dev/stdout}"
echo "portal_published=${portal_published}" >> "${GITHUB_OUTPUT:-/dev/stdout}"
