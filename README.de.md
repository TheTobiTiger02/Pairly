<div align="center">

<img src="src/windows/Pairly.Windows/Assets/PairlyMark.svg" width="96" height="96" alt="Pairly-Logo">

# Pairly

**Dein Android-Handy auf deinem Windows-PC.**<br>
Nachrichten, Benachrichtigungen, Fotos, Dateien, eine gemeinsame Zwischenablage und dein Handybildschirm, privat über dein eigenes WLAN.

[English](README.md) · [Datenschutz](PRIVACY.md) · [Releases](https://github.com/TheTobiTiger02/Pairly/releases)

<a href="https://apps.microsoft.com/detail/9NDLWS4D52HM"><img src="https://get.microsoft.com/images/de-de%20dark.svg" height="56" alt="Bei Microsoft herunterladen"></a>

<a href="https://github.com/TheTobiTiger02/Pairly/releases/latest/download/Pairly-Setup.exe"><img src="https://img.shields.io/badge/Windows-Pairly--Setup.exe%20laden-0078D4?style=for-the-badge" alt="Pairly-Setup.exe für Windows herunterladen"></a>
<a href="https://github.com/TheTobiTiger02/Pairly/releases/latest/download/Pairly.apk"><img src="https://img.shields.io/badge/Android-Pairly.apk%20laden-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Pairly.apk für Android herunterladen"></a>

[![Neueste Version](https://img.shields.io/github/v/release/TheTobiTiger02/Pairly?label=neueste&color=4F5BE8)](https://github.com/TheTobiTiger02/Pairly/releases/latest)

<img src="docs/screenshots/windows.png" width="820" alt="Pairly unter Windows: Startseite und Kopplung bei der Einrichtung">

<img src="docs/screenshots/android.png" width="820" alt="Pairly auf Android: Willkommen, ein Einrichtungsschritt, Startseite und gemeinsame Zwischenablage">

</div>

## Was du damit machen kannst

| | |
| --- | --- |
| 💬 **Nachrichten** | Lies deine SMS-Unterhaltungen und antworte über die Tastatur. |
| 🔔 **Benachrichtigungen** | Sieh die Benachrichtigungen deines Handys am PC, antworte darauf und schalte unwichtige Apps stumm. |
| 🖼️ **Fotos** | Durchsuche alle Fotos auf deinem Handy nach Monaten, sieh sie in voller Größe an und speichere sie auf dem PC. |
| 📁 **Dateien** | Schicke Dateien in beide Richtungen zwischen Handy und PC. |
| 📋 **Zwischenablage** | Auf einem Gerät kopieren, auf dem anderen einfügen, für Text und Bilder, mit allen verbundenen Handys. |
| 📱 **Handybildschirm** | Spiegle dein Handy in einem Fenster und steuere es mit Maus und Tastatur. |
| 📞 **Anrufe** | Sieh, wer anruft, und nimm Anrufe am PC an oder lehne sie ab. |
| 👥 **Mehrere Handys** | Verbinde mehrere Android-Handys mit einem PC und wechsle zwischen ihnen. |

Kein Konto, keine Cloud, keine Werbung, kein Tracking. Die Geräteverbindung ist verschlüsselt und an deinen PC gebunden. Optionale Mediensuchen nutzen externe Dienste. Details stehen in den [Datenschutzhinweisen](PRIVACY.md). Nur der Player für Aufnahmen vom PC ist noch auf Englisch.

### Vorschau für Baton-Nutzer

Unter **Fortsetzen** findest du die Übergabe von Browserseiten und Medien, die PC-Fernbedienung, Fensterstreaming, Audio in beide Richtungen und freigegebene Ordner. Dafür brauchst du auf beiden Geräten Pairly ab Version 1.10.0 und mindestens Android 10. Unter **Fortsetzen → Einstellungen** auf dem PC legst du die Freigaben für jedes Gerät einzeln fest. [Anleitung zum Wechsel von Baton](docs/baton-migration.md) (Englisch).

## In 3 Schritten startklar

1. **Installiere Pairly auf deinem PC.** Über den [Microsoft Store](https://apps.microsoft.com/detail/9NDLWS4D52HM) (empfohlen) oder mit [`Pairly-Setup.exe`](https://github.com/TheTobiTiger02/Pairly/releases/latest/download/Pairly-Setup.exe). Die Setup-Datei braucht keine Administratorrechte und aktualisiert sich selbst. Nutze nur eine der beiden Varianten.
   > Die Setup-Datei ist nicht signiert, deshalb warnt Windows SmartScreen einmal: Wähle **Weitere Informationen → Trotzdem ausführen**. Die Store-Version zeigt keine Warnung.
2. **Installiere Pairly auf deinem Handy.** Lade [`Pairly.apk`](https://github.com/TheTobiTiger02/Pairly/releases/latest/download/Pairly.apk) auf dem Handy herunter (oder scanne den QR-Code, den die PC-App zeigt) und erlaube die Installation aus deinem Browser, wenn Android fragt. Ab Android 8.0.
3. **Kopple die beiden.** Beim ersten Start führen dich beide Apps durch alles: Scanne den QR-Code am PC mit deinem Handy und schalte dann die Funktionen ein, die du willst. Handy und PC müssen im selben Netzwerk sein.

Beide Apps halten sich selbst aktuell und zeigen nach einem Update, was neu ist.

<details>
<summary><b>Optional, empfohlen: Power-Modus auf Android</b></summary>

Der Power-Modus nutzt die kostenlose App [Shizuku](https://shizuku.rikka.app/), mit der Pairly auf dem Handy selbst die Rechte einer USB-Debugging-Sitzung bekommt. Einmal eingerichtet (etwa fünf Minuten, bei der Einrichtung oder unter **Einstellungen → Power-Modus**), bekommst du:

- **Zwischenablage im Hintergrund**, aus jeder App (normalerweise darf nur die App im Vordergrund sie lesen).
- **Spiegeln ohne die Nachfrage** von Android, auch nach einem Neustart.
- **Echte Touch- und Tasteneingaben** vom PC: genaue Gesten, Multitouch und jede Taste.
- **Alle Berechtigungen mit einem Tipp** statt einzeln über die Einstellungen.

Shizuku braucht Debugging über WLAN nur zum Starten. Pairly schaltet es danach gleich wieder aus, damit es nicht an bleibt (Schalter unter **Einstellungen → Power-Modus**). Öffne nach einem Neustart Shizuku und tippe auf Start, außer dein Handy startet es selbst (Shizuku 13.6+ ab Android 13). Beide Apps zeigen, ob der Power-Modus an ist.

Ohne Power-Modus funktioniert alles andere trotzdem: Die Zwischenablage synchronisiert, solange Pairly geöffnet ist (und du kannst sie über Teilen-Menü, Benachrichtigung oder Schnelleinstellungen senden), und Android fragt vor jedem Spiegeln nach.
</details>

<details>
<summary><b>Aussehen</b></summary>

Beide Apps sehen aus wie ein Teil des Systems, auf dem sie laufen: am PC mit den Bedienelementen und der Schrift von Windows 11, am Handy mit Material 3. Sie folgen dem hellen oder dunklen Modus und der Akzentfarbe des Systems. Unter **Einstellungen → Darstellung** gibt es acht weitere Farben.
</details>

## Hilfe

- **Das Handy findet den PC nicht.** Prüfe, ob beide im selben WLAN sind (kein Gastnetz), und erlaube Pairly in der Windows-Firewall für **private** Netzwerke, wenn Windows fragt.
- **Die Verbindung bricht im Hintergrund ab.** Erlaube Pairly, ohne Akku-Einschränkungen zu laufen. Unter **Einstellungen → Handyfunktionen → Verbunden bleiben** gibt es dafür einen Button.
- Weitere Antworten findest du unter **Hilfe** in beiden Apps. Einen Fehler gefunden? [Erstelle ein Issue](https://github.com/TheTobiTiger02/Pairly/issues).

Informationen für Entwickler (Build, Aufbau, Releases) stehen in der [englischen README](README.md#for-developers).
