#!/bin/bash
run() { timeout 6 ./gl.exe many "$@" > many.txt; rc=$?; sed 's/^/RESULT /' many.txt; [ $rc = 0 ] || echo "RESULT $* ended $rc"; }
run
for w in nothing showhide busymove busysize busyframe busystyle busyproc busycloak busypaint busymax; do run $w; done
run showhide d; run busymove d; run showhide o; run busymove o
