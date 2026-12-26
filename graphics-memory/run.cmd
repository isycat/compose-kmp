@echo off
cd /d "%~dp0"
(
for %%s in (close close-own close-small close-current close-hide close-late hide reparent sizes sizes-back sizes-finish sizes-child sizes-grow) do probe.exe %%s 6 visible
for %%s in (close sizes) do probe.exe %%s 6 hidden
for %%s in (handles handles-closed share-never-new share-after-new share-atonce-new share-after-one share-atonce-one) do probe.exe %%s 4 visible
hostwindows.exe close 6
hostwindows.exe sizes 2
hostwindows.exe sizes-back 2
) > results.txt 2>&1
