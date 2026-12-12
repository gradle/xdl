#!/usr/bin/env bash
# SessionEnd hook: stop the warm xdl-lsp socket server this workspace booted and clean up its
# socket + pidfile. Safe no-op if nothing is running.

# Sourcing the lib is the whole preamble: it sets `set -u` and fills XDL_KEY/HASH/SOCK/PID (and
# exits this hook 0 when no hashing tool is available — nothing this hook could have booted, then).
# `|| exit 0` covers the other degradation: an unreadable lib must no-op, never fall through to the
# kill below with the XDL_* variables unset.
# shellcheck source=lib-socket-path.sh
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib-socket-path.sh" || exit 0

killed=0
if [ -f "$XDL_PID" ]; then
  pid="$(cat "$XDL_PID" 2>/dev/null)"
  # Only a pid of digits counts, since the Windows branch puts the pid into a PowerShell command.
  case "$pid" in ''|*[!0-9]*) pid="" ;; esac
  if [ -n "$pid" ] && [ "$XDL_WINDOWS" = 1 ]; then
    # Deliberate: on Windows, one PowerShell call checks the identity of the process and stops it, and not
    # `ps` and `kill` as below. Git Bash's `ps` has no `-o`, and its `kill` takes a Cygwin process id.
    powershell.exe -NoProfile -NonInteractive -Command \
      "\$p = Get-CimInstance Win32_Process -Filter 'ProcessId = $pid'; if (\$p.CommandLine -like '*xdl-lsp*') { Stop-Process -Id $pid -Force -ErrorAction Stop; exit 0 }; exit 1" \
      >/dev/null 2>&1 && killed=1
  elif [ -n "$pid" ]; then
    # IDENTITY CHECK before the kill: a recorded pid can have been recycled by the OS into an
    # unrelated process (sessions are long, the record outlives crashes), and killing that would
    # be a hook taking down a stranger's process. `ps -o command=` is the portable spelling —
    # /proc is Linux-only and this runs on macOS too.
    case "$(ps -o command= -p "$pid" 2>/dev/null)" in
      *xdl-lsp*) kill "$pid" 2>/dev/null && killed=1 ;;
    esac
  fi
  rm -f "$XDL_PID"
fi

# Only unlink the socket when we actually killed OUR server. A foreign/absent pid means the record
# was stale — the socket may well belong to a live server this hook never started (another session's
# boot, or a client lazy-boot), and unlinking it would strand that server invisible to every later
# client (which would then probe-connect nothing and boot a duplicate).
[ "$killed" = 1 ] && rm -f "$XDL_SOCK"
exit 0
