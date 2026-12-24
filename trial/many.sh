#!/bin/bash
run() { timeout 5 ./gl.exe many "$@" > many.txt; rc=$?; sed 's/^/RESULT /' many.txt; [ $rc = 0 ] || echo "RESULT $* ended $rc"; }
run
for w in nothing showhide busymove busysize busyframe busystyle busycloak busymax; do run $w; done
for how in d o s c m; do run showhide $how; run busymove $how; done
