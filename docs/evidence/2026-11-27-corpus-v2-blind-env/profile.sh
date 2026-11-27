#!/bin/bash
# profile.sh <role> -> prints a deny-default sandbox profile for that role
R=/private/tmp/dinner-corpus-blind; role="$1"; H=/Users/wiyarmir
cat <<SB
(version 1)
(allow default)
(deny file-read* file-write*)
(deny network-outbound)
(allow network-outbound (remote ip "localhost:*") (remote unix-socket))
(allow file-read-metadata)
(allow file-read* (literal "/"))
(allow file-read* (subpath "/System") (subpath "/usr") (subpath "/bin") (subpath "/sbin") (subpath "/Library/Apple") (subpath "/Library/Developer/CommandLineTools") (subpath "/Applications/Xcode.app") (subpath "/private/var/db/dyld") (subpath "/private/var/db/timezone") (subpath "/private/etc") (subpath "/opt/homebrew") (subpath "/dev") (literal "$H/.local/share/claude/versions/2.1.332") (subpath "/private/var/select") (literal "/private/var/db/xcode_select_link"))
(allow file-read* (subpath "$R/bundle"))
$( [[ "$role" == overlap-* ]] && echo "(allow file-read* (subpath \"$R/prior\"))" )
(allow file-read* file-write* (subpath "$R/bundle/out") (subpath "$R/roles/$role") (subpath "$R/rt/$role") (subpath "/dev/null") (subpath "/dev/tty") (subpath "/dev/dtracehelper"))
SB
