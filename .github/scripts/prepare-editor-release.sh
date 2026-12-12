#!/usr/bin/env bash
# Checks that an editor package can be released, and writes the notes of its draft
# (`contributing/releasing-editors.md`).
# `GH_TOKEN` needs push access, since GitHub lists drafts only to such tokens.
set -euo pipefail

if [[ $# -ne 4 ]]; then
  echo "usage: $0 <version> <tag> <changelog> <notes file>" >&2
  exit 2
fi

version=$1
tag=$2
changelog=$3
notes=$4

if [[ ! $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "::error::The version $version is not a release version x.y.z. Run the workflow on a release branch, whose version has no qualifier (contributing/releasing-editors.md)."
  exit 1
fi

set +e
git ls-remote --exit-code --tags origin "refs/tags/$tag" > /dev/null
status=$?
set -e
case $status in
  0)
    echo "::error::The tag $tag exists already. Raise the version."
    exit 1
    ;;
  2)
    # No such tag.
    ;;
  *)
    echo "::error::The tags of origin could not be listed (git ls-remote exited with $status)."
    exit 1
    ;;
esac

# A draft has no tag yet.
existing=$(gh api "repos/$GITHUB_REPOSITORY/releases" --paginate --jq ".[] | select(.tag_name == \"$tag\") | .html_url")
if [[ -n $existing ]]; then
  echo "::error::A release or a draft of $tag exists already: $existing"
  exit 1
fi

heading=$(grep -m 1 '^## ' "$changelog" || true)
if [[ $heading != "## $version" ]]; then
  echo "::error file=$changelog::The first section of $changelog is '$heading', and not '## $version'."
  exit 1
fi

awk -v heading="## $version" '
  $0 == heading { in_section = 1; next }
  in_section && /^## / { exit }
  in_section { print }
' "$changelog" > "$notes"
if ! grep -q '[^[:space:]]' "$notes"; then
  echo "::error file=$changelog::The section '## $version' of $changelog is empty."
  exit 1
fi
