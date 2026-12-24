#!/usr/bin/env bash
# Runs in CI on a verified main. Publishes the version in pom.xml if it has no release yet; otherwise
# opens or refreshes the pull request that raises the version, when the application has changed.
set -euo pipefail

branch=release/next
shipped=(src/main pom.xml .mvn mvnw mvnw.cmd compose.yaml observability scripts .env.example)

version=$(sed -n '/<artifactId>secondbrain</{n;s/.*<version>\(.*\)<\/version>.*/\1/p;}' pom.xml)
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+(-SNAPSHOT)?$ ]] || { echo "unexpected version in pom.xml: '$version'" >&2; exit 1; }

if [[ $version == *-SNAPSHOT ]]; then
  next=${version%-SNAPSHOT}
elif ! git rev-parse --quiet --verify "refs/tags/v$version" > /dev/null; then
  gh release create "v$version" --target "$GITHUB_SHA" --title "SecondBrain $version" --generate-notes
  exit 0
elif git diff --quiet "v$version" HEAD -- "${shipped[@]}"; then
  echo "nothing to release since v$version"
  exit 0
else
  IFS=. read -r major minor patch <<< "$version"
  # Only dependency updates since the last release: raise the patch number. Anything else: the minor one.
  authors=$(git log --format=%an "v$version..HEAD" -- "${shipped[@]}")
  if grep -qvxF 'dependabot[bot]' <<< "$authors"; then
    next=$major.$((minor + 1)).0
  else
    next=$major.$minor.$((patch + 1))
  fi
fi

git config user.name 'github-actions[bot]'
git config user.email '41898282+github-actions[bot]@users.noreply.github.com'
git switch --quiet --force-create "$branch"
sed -i "/<artifactId>secondbrain</{n;s/>.*</>$next</;}" pom.xml
git commit --quiet --message "Release $next" pom.xml

pr=$(gh pr list --head "$branch" --base main --state open --json number -q '.[].number')
# An unchanged pull request keeps its commit, and with it any approval.
if [ -n "$pr" ] && git fetch --quiet origin "$branch" && git diff --quiet FETCH_HEAD HEAD; then
  echo "release pull request #$pr is up to date"
  exit 0
fi
git push --quiet --force origin "$branch"

notes=$(mktemp)
{
  echo "Merging this pull request, once it is reviewed and Verify is green, publishes SecondBrain $next. An approval by the owner merges it too."
  echo
  gh api "repos/$GH_REPO/releases/generate-notes" -f tag_name="v$next" -f target_commitish="$GITHUB_SHA" --jq .body
} > "$notes"
truncate --size='<60000' "$notes"

if [ -n "$pr" ]; then
  gh api --silent -X PATCH "repos/$GH_REPO/pulls/$pr" -f title="Release $next" -F body=@"$notes"
else
  pr=$(gh api "repos/$GH_REPO/pulls" -f title="Release $next" -f head="$branch" -f base=main -F body=@"$notes" --jq .number)
fi
gh api --silent "repos/$GH_REPO/pulls/$pr/requested_reviewers" -f "reviewers[]=$OWNER"
# A push made with GITHUB_TOKEN starts no workflows, so verify the release branch explicitly.
gh workflow run verify.yml --ref "$branch"
