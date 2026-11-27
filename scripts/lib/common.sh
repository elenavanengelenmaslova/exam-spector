#!/usr/bin/env bash
# Shared helpers for the scenario runner scripts. Meant to be sourced.
# Targets bash 3.2. Never enables xtrace and never prints credential variables.

# Exit codes (design.md, "Exit codes").
EXIT_OK=0
EXIT_FAILED=1
EXIT_USAGE=2
export EXIT_OK EXIT_FAILED EXIT_USAGE

# log <message...>: informational line on stderr.
log() {
  printf '[info] %s\n' "$*" >&2
}

# warn <message...>: warning line on stderr.
warn() {
  printf '[warn] %s\n' "$*" >&2
}

# die_usage <message...>: bad usage; exits 2 before any request is sent.
die_usage() {
  printf '[usage] %s\n' "$*" >&2
  exit "${EXIT_USAGE}"
}

# die_config <message...>: bad configuration or missing prerequisite; exits 2.
die_config() {
  printf '[config] %s\n' "$*" >&2
  exit "${EXIT_USAGE}"
}

# utc_compact: current UTC time as YYYYMMDDTHHMMSSZ.
utc_compact() {
  date -u +%Y%m%dT%H%M%SZ
}

# now_epoch: current time in whole seconds since the epoch.
now_epoch() {
  date +%s
}
