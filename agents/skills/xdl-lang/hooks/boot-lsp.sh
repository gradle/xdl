#!/usr/bin/env bash
# SessionStart hook: boot a warm xdl-lsp socket server for this workspace, so the first
# `xdl-lsp-client validate` doesn't pay JVM+registry cold start. This is a COLD-START
# OPTIMIZATION ONLY — correctness rests on the client's lazy-boot (design C2). If anything here
# is a no-op or fails, the client still boots the server on demand.
#
# No-op (exit 0) when xdl-lsp isn't on PATH → reference-only degraded mode. Idempotent: skips
# whenever the socket FILE is already there (see the skip check below).

command -v xdl-lsp >/dev/null 2>&1 || exit 0

# Sourcing the lib is the whole preamble: it sets `set -u` and fills XDL_KEY/HASH/SOCK/PID (and
# exits this hook 0 when no hashing tool is available — no warm boot, lazy-boot still covers us).
# `|| exit 0` covers the other degradation: an unreadable lib must no-op, never fall through to the
# boot below with the XDL_* variables unset.
# shellcheck source=lib-socket-path.sh
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib-socket-path.sh" || exit 0

mkdir -p "$(dirname "$XDL_SOCK")" 2>/dev/null || exit 0

# Skip on the SOCKET FILE alone — deliberately NOT "pid alive AND socket exists". That older
# compound booted a second server whenever the pid was alive but the socket file was missing,
# and then overwrote the pid file, orphaning the first server for the rest of the session. A
# stale socket file needs no boot from here either: the client's lazy-boot recovers it via the
# server's bind-first dance (probe-connect, unlink the corpse, rebind), and booting here in
# parallel would just race that.
[ -e "$XDL_SOCK" ] && exit 0

# Boot detached; record the pid for teardown.
nohup xdl-lsp --socket "$XDL_SOCK" >/dev/null 2>&1 &
if [ "$XDL_WINDOWS" = 1 ]; then
  # A subshell in the background records the Windows process id of the server's JVM
  # (`SocketPath.pidFileForKey` in `:xdl-lsp-client`). Its standard streams are redirected, so that the
  # hook runner does not wait on its pipes.
  #
  # Deliberate: not `$!`, which in Git Bash is a Cygwin process id and not a Windows one.
  #
  # Deliberate: the subshell polls PowerShell, and does not wait for the socket file first. Whether Git
  # Bash's `-e` finds an `AF_UNIX` socket file, a reparse point on Windows, is not recorded.
  (
    pid=""
    i=0
    while [ -z "$pid" ] && [ "$i" -lt 60 ]; do
      sleep 1
      pid="$(xdl_windows_server_pid)"
      i=$((i + 1))
    done
    [ -n "$pid" ] && printf '%s\n' "$pid" > "$XDL_PID"
  ) </dev/null >/dev/null 2>&1 &
else
  echo $! > "$XDL_PID"
fi
exit 0
