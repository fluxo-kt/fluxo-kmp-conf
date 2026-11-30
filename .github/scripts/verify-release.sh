#!/usr/bin/env bash
set -euo pipefail

fail() {
  echo "::error::$*"
  exit 1
}

catalog_version="$(
  awk -F '"' '/^version[[:space:]]*=/ { print $2; exit }' gradle/libs.versions.toml
)"

[[ -n "${catalog_version}" ]] || fail "Could not read release version from gradle/libs.versions.toml"
[[ "${GITHUB_REF_TYPE:-}" == "tag" ]] || fail "Release workflow must run from a tag"
[[ "${GITHUB_REF_NAME:-}" == "v${catalog_version}" ]] ||
  fail "Tag ${GITHUB_REF_NAME:-<unset>} does not match catalog version ${catalog_version}"

tag_commit="$(git rev-list -n 1 "${GITHUB_REF_NAME}" 2>/dev/null)" ||
  fail "Tag ${GITHUB_REF_NAME} is not present in the checkout"
[[ "${tag_commit}" == "${GITHUB_SHA}" ]] ||
  fail "Tag ${GITHUB_REF_NAME} points to ${tag_commit}, but workflow SHA is ${GITHUB_SHA}"

grep -Fq "## [${catalog_version}]" CHANGELOG.md ||
  fail "CHANGELOG.md has no section for ${catalog_version}"

if gh release view "${GITHUB_REF_NAME}" >/dev/null 2>&1; then
  fail "GitHub release ${GITHUB_REF_NAME} already exists"
fi

# Single source of truth for "is this a pre-release". Semver places the marker
# after a hyphen (e.g. v0.15.0-alpha01); anchoring on `-` avoids false positives
# like a hypothetical v1.0-march matching "rc". Consumed by gh_release to mark
# the GitHub release as a pre-release.
prerelease=false
if [[ "${GITHUB_REF_NAME}" =~ -(alpha|beta|rc) ]]; then
  prerelease=true
fi

{
  echo "version=${catalog_version}"
  echo "tag=${GITHUB_REF_NAME}"
  echo "prerelease=${prerelease}"
} >> "${GITHUB_OUTPUT}"
