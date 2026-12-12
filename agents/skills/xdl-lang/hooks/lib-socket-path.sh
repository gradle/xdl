#!/usr/bin/env bash
# Shared socket-path derivation for the boot/teardown hooks. MUST stay byte-exact with the Kotlin
# client's xdl.lsp.client.SocketPath (design C1) — both derive the same path independently, with
# no runtime file or env handshake, so a mismatch means the hook boots one server and the client
# talks to a different (absent) one.
#
# SOURCING THIS FILE IS THE WHOLE PREAMBLE: it sets `set -u` and derives the paths, so a hook opens
# with one `. lib-socket-path.sh` line and can use XDL_* immediately. (A third hook can't forget
# half of it, and there is no second place for the two to drift.)
#
# Sets `XDL_WINDOWS`, `XDL_KEY`, `XDL_HASH`, `XDL_SOCK` and `XDL_PID`.
set -u

case "$(uname -s 2>/dev/null)" in
  MINGW*|MSYS*|CYGWIN*) XDL_WINDOWS=1 ;;
  *) XDL_WINDOWS=0 ;;
esac

# Prints the path `$1` in the spelling of a Windows key, such as `C:/work/repo` (`SocketPath.windowsSpelling` in
# `:xdl-lsp-client`). `cygpath -m` converts Git Bash's `/c/work/repo` as well as `C:\work\repo`.
xdl_windows_path() {
  local p
  p="$(cygpath -m "$1" 2>/dev/null)" || p="${1//\\//}"
  case "$p" in
    [a-z]:*) p="$(printf '%s' "${p:0:1}" | tr '[:lower:]' '[:upper:]')${p:1}" ;;
  esac
  printf '%s' "$p"
}

# Prints the Windows process id of the JVM of this workspace's server, the `java` process whose command line
# names its socket, or nothing while there is none.
xdl_windows_server_pid() {
  powershell.exe -NoProfile -NonInteractive -Command \
    "Get-CimInstance Win32_Process -Filter \"Name LIKE 'java%'\" | Where-Object { \$_.CommandLine -like '*xdl-lsp-$XDL_HASH.sock*' } | Select-Object -First 1 -ExpandProperty ProcessId" \
    2>/dev/null | tr -d '\r'
}

# Emits the first 16 lowercase hex chars of SHA-256(stdin). `shasum` is a Perl script and is absent
# on minimal Linux images; `sha256sum` (coreutils) is absent on stock macOS — so accept either, in
# that order. Both print "<hex>  -", and both print LOWERCASE hex, so the same `cut` fits.
# Returns 1 when NEITHER exists; callers must degrade rather than derive an empty-hash path (which
# would be a wrong-but-plausible socket the client never looks at).
xdl_sha256_16() {
  if command -v shasum >/dev/null 2>&1; then
    shasum -a 256 | cut -c1-16
  elif command -v sha256sum >/dev/null 2>&1; then
    sha256sum | cut -c1-16
  else
    return 1
  fi
}

xdl_derive_socket() {
  # KEY = git toplevel, else $CLAUDE_PROJECT_DIR, else $PWD — trailing slash stripped, no newline.
  local key
  key="$(git rev-parse --show-toplevel 2>/dev/null)"
  if [ -z "$key" ]; then key="${CLAUDE_PROJECT_DIR:-$PWD}"; fi
  if [ "$XDL_WINDOWS" = 1 ]; then key="$(xdl_windows_path "$key")"; fi
  key="${key%/}"
  [ -z "$key" ] && key="/"
  XDL_KEY="$key"

  # HASH = first 16 hex of SHA-256(KEY). `printf '%s'` emits the key with NO trailing newline, so
  # the digested bytes match key.toByteArray(UTF_8) on the Kotlin side. No hashing tool ⇒ exit 0
  # from the SOURCING hook: no warm boot, and the client's lazy-boot still validates on demand.
  XDL_HASH="$(printf '%s' "$key" | xdl_sha256_16)" || exit 0
  [ -n "$XDL_HASH" ] || exit 0

  # DIR = $XDG_RUNTIME_DIR else $HOME/.cache/xdl  (NOT $TMPDIR — per-session on macOS).
  local dir="${XDG_RUNTIME_DIR:-$HOME/.cache/xdl}"
  if [ "$XDL_WINDOWS" = 1 ]; then dir="$(xdl_windows_path "$dir")"; fi
  XDL_SOCK="$dir/xdl-lsp-$XDL_HASH.sock"
  XDL_PID="$dir/xdl-lsp-$XDL_HASH.pid"
}

xdl_derive_socket
