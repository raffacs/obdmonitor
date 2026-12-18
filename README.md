# OBD Monitor

App Android per leggere i parametri dell'auto con un adattatore ELM327 Bluetooth (classico o BLE).

- Giri, velocità, temperature, carico, farfalla e altri dati: compaiono solo quelli che la tua auto fornisce
- Debimetro (MAF), pressione collettore (MAP) e pressione turbo calcolata (MAP meno atmosferica, fino a circa 1,5 bar)
- Tensione della batteria
- Lettura e cancellazione dei codici guasto del motore
- Modalità demo per provarla senza auto (simula anche un surriscaldamento)
- Se un valore manca per una lettura, il tile tiene l'ultimo valore in grigio per 3 secondi invece di svuotarsi
- Scarta le letture impossibili di velocità, giri e temperature (es. 90 km/h che diventano 12 in un secondo)
- Scheda Anomalie > Diagnostica: condivide quante letture riescono e le risposte dell'adattatore quando non sono valide
- Scheda Anomalie: registra con data e ora i valori fuori soglia (temperature, batteria, MAF, MAP,
  correzioni carburante), i sensori che smettono di rispondere e i codici guasto letti

Richiede Android 7 o successivo.

## Ottenere l'APK con GitHub (serve un account gratuito)

1. Crea un repository su github.com (New repository).
2. Carica tutti i file di questa cartella (Add file > Upload files, trascinando il contenuto).
3. Controlla che esista `.github/workflows/build.yml`. Le cartelle che iniziano con il punto
   spesso non vengono caricate: in quel caso usa Add file > Create new file, scrivi come nome
   `.github/workflows/build.yml` e incolla il contenuto del file.
4. Apri la scheda Actions, attendi il segno verde di "Compila APK" e scarica `OBDMonitor-apk`.
5. Estrai lo zip, copia `app-debug.apk` sul telefono e aprilo, consentendo l'installazione
   da origini sconosciute.

In alternativa apri la cartella con Android Studio e premi Run.

Nota: è un APK di prova. Per installare una versione compilata in seguito può essere
necessario disinstallare prima quella vecchia.

## Uso in auto

1. Inserisci l'adattatore nella presa OBD (di solito sotto il volante).
2. Gira la chiave su quadro acceso (o avvia il motore).
3. Adattatore classico: abbinalo prima dalle impostazioni Bluetooth di Android
   (PIN di solito 1234 o 0000). Adattatore BLE: non abbinarlo, usa "Cerca adattatore BLE"
   (fino ad Android 11 serve anche la localizzazione attiva).
4. Apri l'app, premi Connetti e scegli l'adattatore.

Non usare il telefono mentre guidi. Stacca l'adattatore se l'auto resta ferma a lungo.
