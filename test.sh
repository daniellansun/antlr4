#!/usr/bin/env bash
set -euo pipefail

exec mvn verify -DENABLE_JACOCO=true "$@"
