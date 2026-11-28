#!/bin/sh
# Creates a new tag at the current repo state, then builds the
# multi-arch release image and pushes it to GHCR.
# Usage: ./scripts/release.sh v0.1.0
set -eu

TAG="${1:?usage: $0 <tag>, e.g. $0 v0.1.0}"
PACKAGE="ghcr.io/tom2124/hamilcar"

cd "$(dirname "$0")/.."

git rev-parse --verify HEAD >/dev/null 2>&1 ||
  { echo "error: no commits in this repo yet; commit before releasing" >&2; exit 1; }

# `gradlew test` also builds the frontend (processResources -> frontendBuild),
# so this covers backend tests plus the Vite typecheck/bundle.
echo "=== backend tests + frontend build ==="
./gradlew test --no-daemon

git tag "$TAG" --force && git push origin "$TAG"

echo "=== release package ${PACKAGE} version ${TAG} ==="
docker buildx inspect hamilcar-builder >/dev/null 2>&1 ||
  docker buildx create --name hamilcar-builder
docker buildx use hamilcar-builder

docker buildx build --platform linux/amd64,linux/arm64 \
  --build-arg "APP_VERSION=${TAG}" \
  -t "${PACKAGE}:${TAG}" \
  -t "${PACKAGE}:latest" \
  --push .

echo "pushed ${PACKAGE}:${TAG} and ${PACKAGE}:latest"
