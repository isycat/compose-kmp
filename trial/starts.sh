#!/bin/bash
# single starts and many windows a program, the old and the new by turns
declare -A bad gl
for i in $(seq 1 30); do for w in old new; do
  rc=0; timeout 20 ./$w/starts.exe 1 > o.txt 2>&1 || rc=$?
  [ $rc = 0 ] || { bad[$w]=$(( ${bad[$w]:-0}+1 )); echo "RESULT $w single $i ended $rc $(grep -m1 Exception o.txt)"; }
  grep -q "OpenGL 1" o.txt && gl[$w]=$(( ${gl[$w]:-0}+1 ))
done; done
for w in old new; do echo "TOTAL $w single: ${bad[$w]:-0} of 30 crashed, ${gl[$w]:-0} drew by OpenGL"; done
declare -A mbad
for i in $(seq 1 6); do for w in old new; do
  rc=0; timeout 40 ./$w/starts.exe 25 > o.txt 2>&1 || rc=$?
  [ $rc = 0 ] || { mbad[$w]=$(( ${mbad[$w]:-0}+1 )); }
  echo "RESULT $w many $i ended $rc $(grep -m1 'Exception\|opened' o.txt)"
done; done
for w in old new; do echo "TOTAL $w 25 windows: ${mbad[$w]:-0} of 6 crashed"; done
