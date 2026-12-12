#!/bin/bash
# Installa l'app sull'emulatore, avvia la demo e salva le schermate.
mkdir -p anteprima
adb install -g app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n it.obdmonitor/.MainActivity
sleep 8

centro() {  # stampa il centro dell'elemento con quel testo
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb shell cat /sdcard/ui.xml | python3 -c '
import re,sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if sys.argv[1].lower() in n.lower():
        a,b,c,d = map(int, re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n).groups())
        print((a+c)//2, (b+d)//2); break
' "$1"
}

adb exec-out screencap -p > anteprima/1-avvio.png
ERRORI=$(centro 'text="Leggi errori"')
SCHEDA=$(centro 'text="Anomalie')
adb shell input tap $(centro 'text="Connetti"'); sleep 3
adb shell input tap $(centro 'demo (senza auto)'); sleep 8
adb exec-out screencap -p > anteprima/2-demo.png
adb shell input tap $ERRORI; sleep 4
adb exec-out screencap -p > anteprima/3-errori.png
adb shell input keyevent BACK; sleep 2
adb shell input tap $SCHEDA; sleep 3
adb exec-out screencap -p > anteprima/4-anomalie.png
adb shell am force-stop it.obdmonitor
adb shell am start -W -n it.obdmonitor/.MainActivity; sleep 5
adb shell input tap $SCHEDA; sleep 3
adb exec-out screencap -p > anteprima/5-dopo-riavvio.png
adb logcat -d -b crash > anteprima/crash.txt
