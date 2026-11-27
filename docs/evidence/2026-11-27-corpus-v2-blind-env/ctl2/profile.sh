#!/bin/bash
# profile.sh <role> <port> <read-only paths (colon-separated)> <read-write paths (colon-separated)>
# Deny-by-default for files (including metadata), network, unix sockets, mach and IPC; explicit allows only.
R=/private/tmp/dinner-corpus-blind; role="$1"; port="$2"; ro="$3"; rw="$4"; H=/Users/wiyarmir
CL=$H/.local/share/claude/versions/2.1.332
anc(){ p="$1"; while [ "$p" != "/" ]; do p=$(dirname "$p"); echo "(literal \"$p\")"; done; }
cat <<SB
(version 1)
(deny default)
(allow process-fork process-exec process-info* signal sysctl-read pseudo-tty file-ioctl)
(allow iokit-open (iokit-user-client-class "RootDomainUserClient"))
(allow mach-lookup (global-name "com.apple.system.opendirectoryd.libinfo") (global-name "com.apple.system.notification_center") (global-name "com.apple.logd") (global-name "com.apple.diagnosticd") (global-name "com.apple.system.logger") (global-name "com.apple.coreservices.launchservicesd") (global-name "com.apple.CoreServices.coreservicesd") (global-name "com.apple.trustd.agent") (global-name "com.apple.SecurityServer"))
(allow ipc-posix-shm-read-data ipc-posix-shm-read-metadata (ipc-posix-name "apple.shm.notification_center"))
(allow network-outbound (remote ip "localhost:$port"))
(allow network-outbound (remote unix-socket (subpath "$R/rt/$role")))
(allow network-bind network-inbound (local unix-socket (subpath "$R/rt/$role")))
(allow system-socket)
(allow file-read* (subpath "/System") (subpath "/usr") (subpath "/bin") (subpath "/sbin") (subpath "/Library/Apple") (subpath "/private/var/db/dyld") (subpath "/private/var/db/timezone") (subpath "/private/etc") (subpath "/opt/homebrew") (literal "/dev/null") (literal "/dev/random") (literal "/dev/urandom") (literal "/dev/zero") (literal "/dev/tty") (literal "/dev/dtracehelper") (literal "$CL") (literal "/") (literal "/etc") (literal "/tmp") (literal "/var") (literal "/opt"))
(allow file-read-metadata $(anc "$CL" | tr '\n' ' ') $(anc "$R/rt/$role/x" | tr '\n' ' ') $(anc "$R/roles/$role/x" | tr '\n' ' '))
(allow file-read* file-write* (literal "/dev/null") (literal "/dev/tty") (literal "/dev/dtracehelper") (subpath "$R/roles/$role") (subpath "$R/rt/$role"))
SB
IFS=: ; for p in $ro; do [ -n "$p" ] && { echo "(allow file-read* (subpath \"$p\"))"; echo "(allow file-read-metadata $(anc "$p/x" | tr '\n' ' '))"; }; done
for p in $rw; do [ -n "$p" ] && { echo "(allow file-read* file-write* (subpath \"$p\"))"; echo "(allow file-read-metadata $(anc "$p/x" | tr '\n' ' '))"; }; done
