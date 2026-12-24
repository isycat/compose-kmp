#!/bin/bash
# single starts, the old and the new by turns; where one stands still, its threads' stacks
cdb="/c/Program Files (x86)/Windows Kits/10/Debuggers/x64/cdb.exe"; ls "$cdb" || echo "RESULT no cdb"
declare -A bad gl still; shown=0; end=$((SECONDS+100)); n=0
while [ $SECONDS -lt $end ]; do n=$((n+1)); for w in old new; do
  ./$w/starts.exe 1 > o.txt 2>&1 & p=$!; t=0
  while kill -0 $p 2>/dev/null && [ $t -lt 60 ]; do sleep 0.1; t=$((t+1)); done
  if kill -0 $p 2>/dev/null; then
    still[$w]=$(( ${still[$w]:-0}+1 )); echo "RESULT $w $n stands still"
    if [ $shown -lt 3 ]; then shown=$((shown+1)); MSYS_NO_PATHCONV=1 timeout 60 "$cdb" -p $(cat /proc/$p/winpid) -c '~*k 40;qd' 2>&1 | grep -v "^ModLoad\|^\*\*\*" | sed "s/^/STACK $w $n /" ; fi
    kill -9 $p; taskkill //F //IM starts.exe >/dev/null 2>&1
  fi
  rc=0; wait $p 2>/dev/null || rc=$?
  if [ $t -lt 60 ] && [ $rc != 0 ]; then bad[$w]=$(( ${bad[$w]:-0}+1 )); echo "RESULT $w $n ended $rc $(grep -m1 -o 'Exception: .*' o.txt)"; fi
  grep -h TIME o.txt >> times-$w.txt
  grep -q "OpenGL 1" o.txt && gl[$w]=$(( ${gl[$w]:-0}+1 ))
done; done
for w in old new; do echo "TOTAL $w $n starts, ${bad[$w]:-0} crashed, ${still[$w]:-0} stood still, ${gl[$w]:-0} drew by OpenGL"; done
for w in old new; do for c in 3 5 7; do echo "TIMES $w $(sed -n 2p <(echo; echo $c | sed 's/3/first frame ms/;s/5/first OpenGL frame ms/;s/7/longest gap ms/')) median $(cut -d' ' -f$c times-$w.txt | sort -n | awk '{a[NR]=$1}END{print a[int((NR+1)/2)], "90th", a[int(NR*0.9)], "of", NR}')"; done; done
