# FitTrack (Java) – Backend für Apache Tomcat 9

Java-Portierung des Projekts „FitTrack“ (Projekt Webtechnologien). Das Backend (vorher Node.js + Express)
läuft jetzt als Webanwendung in **Apache Tomcat 9** (Servlet 4.0, `javax.servlet`). Das Frontend
(HTML, CSS, JavaScript) bleibt JavaScript, wird mit Webpack gebaut und als statischer Inhalt in der WAR ausgeliefert.

Funktionen, Berechnungen, Texte und JSON-Antworten entsprechen dem Original. Das ist per Test abgesichert:
600 Trainingspläne, 45 Essenspläne und alle Berechnungen sind byte-gleich zu den Ergebnissen des Node-Codes.

**Technik:** Java 17 · Servlets/Filter/Listener · SQLite (sqlite-jdbc) · Jackson · BouncyCastle (scrypt) ·
javax.crypto (AES-256-GCM, HKDF, HMAC) · Anthropic Java SDK · java.net.http (USDA) · JUnit 5 · Webpack

---

## Schnellstart

Voraussetzungen: **JDK 17 oder neuer**, **Tomcat 9** (getestet mit 9.0.123 auf JDK 25).
Maven muss nicht installiert sein, der Maven Wrapper (`./mvnw`) lädt Maven 3.9.16 beim ersten Aufruf.

```bash
cd fittrack-java
./mvnw clean package                                   # baut target/fittrack-java.war (inkl. 162 Tests)
cp target/fittrack-java.war ~/Server/apache-tomcat-9.0.123/webapps/
~/Server/apache-tomcat-9.0.123/bin/startup.sh
open http://localhost:8080/fittrack-java/
```

- Ohne Tests bauen: `./mvnw clean package -DskipTests`
- Statusabfrage: `curl http://localhost:8080/fittrack-java/api/health`
- Neu deployen: neue WAR nach `webapps/` kopieren. Tomcat tauscht sie im laufenden Betrieb aus, die Daten bleiben erhalten.
- Beenden: `~/Server/apache-tomcat-9.0.123/bin/shutdown.sh`

Beim ersten Start legt FitTrack `~/.fittrack/` an (Rechte 700) und darin `fittrack.properties` mit einem
zufälligen **Master-Key** (Rechte 600) sowie die Datenbank `fittrack.db`. Beides liegt außerhalb der WAR und
übersteht jedes Neu-Deployen. **Geht der Master-Key verloren, sind die verschlüsselten Daten nicht mehr lesbar.**

### In IntelliJ

*File → Open →* `pom.xml` *→ Open as Project*. Als Projekt-SDK ein JDK ab 17 wählen. Die Maven-Ziele
(`package`, `test`) laufen direkt aus dem Maven-Fenster. Zum Starten aus IntelliJ eine Tomcat-Konfiguration
(*Run → Edit Configurations → Tomcat Server → Local*, Ultimate-Edition) mit dem Artefakt `fittrack-java:war`
und dem Application Context `/fittrack-java` anlegen. Alternativ die WAR wie oben kopieren.

In der Community-Edition gibt es keine Tomcat-Konfiguration. Dort startet das Maven-Profil `dev` die WAR
direkt in einem eigenen Tomcat 9 auf Port 8090, ohne Kopieren nach `webapps/`:

```bash
./mvnw -Pdev package cargo:run      # http://localhost:8090/fittrack-java/ , beenden mit Strg+C
```

Das Profil nutzt die Tomcat-Installation aus der Property `tomcat.home` in der `pom.xml`
(Standard `~/Server/apache-tomcat-9.0.123`) und verändert sie nicht.

---

## Konfiguration

Einstellungen stehen in `~/.fittrack/fittrack.properties` (Zeilen `SCHLÜSSEL=Wert`, `#` für Kommentare).
**Umgebungsvariablen gleichen Namens haben Vorrang.** Änderungen gelten nach einem Neustart von Tomcat
(oder Neu-Deployen). Ein anderes Verzeichnis lässt sich mit der Umgebungsvariablen `FITTRACK_HOME`
(bzw. der System-Property `fittrack.home`) wählen.

| Schlüssel | Standard | Bedeutung |
|---|---|---|
| `MASTER_KEY` | wird erzeugt | 32 Byte, Base64. Daraus werden die Schlüssel für Verschlüsselung und E-Mail-Suchindex abgeleitet |
| `DB_FILE` | `~/.fittrack/fittrack.db` | SQLite-Datenbank |
| `LOCAL_ONLY` | `true` | Nur Anfragen von diesem Rechner annehmen (Tomcat lauscht sonst im ganzen Netz) |
| `SECURE_COOKIES` | `false` | Hinter HTTPS auf `true` setzen |
| `ANTHROPIC_API_KEY` | – | Claude API aktivieren (Key aus platform.claude.com) |
| `AI_MODEL` | `claude-sonnet-5` | Modell |
| `AI_EFFORT` | `medium` | `low`, `medium`, `high`, `xhigh`, `max` |
| `AI_FOOD_MODEL` | `claude-haiku-5-5` | Modell für Essen per Telegram (Foto oder Text ins Tagebuch) |
| `AI_MONTHLY_TOKEN_LIMIT` | `300000` | Tokens pro Nutzer und Monat (Admin kann pro Nutzer abweichen) |
| `AI_GLOBAL_MONTHLY_TOKEN_LIMIT` | `3000000` | Tokens aller Nutzer pro Monat |
| `AI_DAILY_LIMIT` | `20` | Plan-Generierungen pro Nutzer und Tag |
| `USDA_API_KEY` | – | USDA FoodData Central aktivieren (kostenlos: fdc.nal.usda.gov/api-key-signup) |
| `TELEGRAM_BOT_TOKEN` | – | Telegram-Bot einrichten (Token von @BotFather), siehe [Essensplan per Telegram](#essensplan-per-telegram) |
| `WEATHER_ENABLED` | `true` | Wetter für Trainingspläne (Open-Meteo, kostenlos, ohne Key). `false` = keine Anfragen ins Internet |
| `MOCK_AI_DELAY_MS` | `600` | Künstliche Wartezeit des Vorlagen-Generators |
| `LOG_LEVEL` | `INFO` | `SEVERE`, `WARNING`, `INFO`, `FINE`. FitTrack schreibt zusätzlich nach `logs/fittrack.JJJJ-MM-TT.log` |

Ungültige Werte (Tippfehler im Modellnamen, Limit 0) fallen auf den Standard zurück. FitTrack meldet sie beim
Start im Log (`[config] …`) und im Admin-Bereich unter *System*.

Keys werden nie geloggt und nie an den Browser geschickt. Ohne `ANTHROPIC_API_KEY` erstellt der
Vorlagen-Generator die Pläne, der Coach antwortet im Demo-Modus. Ohne `USDA_API_KEY` sucht FitTrack nur in der
deutschen Lebensmitteldatenbank.

---

## Frontend bauen

**`frontend/` in diesem Projekt ist die maßgebliche Quelle des Frontends.** Es ist aus dem Frontend des
Node-Originals entstanden, enthält inzwischen aber alle Erweiterungen (Barcode-Scanner, Kontosicherheit,
Kalender-Abo und weitere) und die Anpassung an den Context-Path. Änderungen gehören nur noch hierher; das
Frontend im Node-Projekt wird nicht mehr nachgezogen.

Das gebaute Frontend liegt bereits in `src/main/webapp`, `./mvnw package` braucht deshalb kein Node.js.
Nach Änderungen am Frontend (Node.js 22 oder neuer):

```bash
cd frontend
npm install
npm run build        # schreibt nach ../src/main/webapp (WEB-INF bleibt erhalten)
cd .. && ./mvnw package
```

Entwicklung mit Auto-Reload: Tomcat starten, dann `npm run dev` in `frontend/` →
http://127.0.0.1:8081/fittrack-java/ (API-Anfragen gehen an den Tomcat auf Port 8080).

Alle Adressen im Frontend sind relativ (`api/...`, `css/style.css`), Webpack nutzt `publicPath: 'auto'`.
Deshalb funktioniert die App unter jedem Context-Path, nicht nur unter `/fittrack-java/`.

---

## Demo-Daten und Admin

Beide Werkzeuge nutzen dieselbe Konfiguration und Datenbank wie Tomcat (`~/.fittrack/`) und dürfen
laufen, während Tomcat läuft.

```bash
# Demo-Zugänge mit 90 Tagen Beispieldaten anlegen bzw. zurücksetzen (eigene Konten bleiben unberührt)
./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.SeedDemo

# Ein bestehendes Konto zum Admin machen (inkl. KI-Zugriff)
./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.MakeAdmin -Dexec.args="deine@email.de"
```

| Konto | E-Mail / Passwort | Rolle |
|---|---|---|
| Demo-Nutzer | demo@fittrack.local / Demo1234! | KI freigegeben, 90 Tage Beispieldaten |
| Admin | admin@fittrack.local / Admin1234! | Admin-Bereich (KI-Freigaben, Tokenlimits) |
| Lena, Tom | lena@fittrack.local, tom@fittrack.local | warten auf KI-Freigabe |

Die Demo-Passwörter stehen nur hier. Das Programm gibt sie nicht aus.

---

## Profilbild, Avatar und Serien

Jeder Nutzer gestaltet sein Profilbild selbst (*Profil → Profilbild anpassen*). Es erscheint in der Seitenleiste,
neben der Begrüßung auf dem Dashboard und im Profil.

- **Avatar:** Hautfarbe, Frisur, Haarfarbe, Augenpartie und Hintergrundfarbe sind frei wählbar.
- **Foto:** Bild auswählen und den Ausschnitt festlegen. Der Browser schneidet es quadratisch zu und verkleinert es
  auf 320 × 320 Pixel; das Original mit seinen Metadaten (z. B. dem Aufnahmeort) verlässt das Gerät nicht.
  Der Server nimmt nur echte JPEG- und PNG-Dateien an und speichert sie verschlüsselt. Nur der Nutzer selbst sieht es.
- **Initialen:** die Anfangsbuchstaben des Namens auf einer Farbe nach Wahl (Standard für neue Konten).

Objekte für den Avatar schalten Nutzer mit zwei Serien frei:

| Serie | Was zählt | Objekte (nötige Länge) |
|---|---|---|
| Ernährungstagebuch | Tage in Folge mit mindestens einem Eintrag | Runde Brille (3), Cap (7), Mütze (14), Kochmütze (30), Pilotenbrille (60), Goldkette (100) |
| Training | Wochen in Folge (Montag bis Sonntag) mit mindestens 2 Trainingstagen | Stirnband (1), Handtuch (2), Schnelle Sonnenbrille (4), Hintergrund Neon-Lime (6), Medaille (8), Kopfhörer (12), Krone (26) |

Der laufende Tag bzw. die laufende Woche darf noch offen sein, ohne dass die Serie reißt. Ein freigeschaltetes
Objekt bleibt erhalten, auch wenn die Serie später endet; nur „Alle Daten zurücksetzen“ im Profil nimmt es wieder.
**Admins haben sofort alle Objekte.** Regeln und Schwellen stehen in `domain/AvatarCatalog.java`, die Zeichnungen
in `frontend/js/ui/avatar.js`; `AvatarCatalogTest` hält beide zusammen. Die Demo-Konten haben bereits Avatare
(der Demo-Nutzer mit Cap und Sonnenbrille aus seinen Serien, der Admin mit Krone).

---

## Insights: Tages-Check-in und Zusammenhänge

Unter *Insights* beantwortet jeder Nutzer abends ein paar eigene Fragen – **Ja/Nein** (z. B. „Hast du heute Koffein
getrunken?“) oder als **Skala** mit Regler (z. B. „Wie viel Stress hattest du heute?“, 1–10). Zehn Vorlagen stehen bereit,
eigene Fragen sind möglich (höchstens 20, pausierbar). Antworten werden sofort gespeichert und lassen sich bis zu
14 Tage rückwirkend nachtragen.

FitTrack vergleicht für jede Frage die Tage mit „Ja“ (bzw. hohem Skalenwert) mit den übrigen Tagen:
Erholung (Energielevel am Morgen), Schlaf, HRV und Ruhepuls **am nächsten Morgen**, dazu jede Skalenfrage am selben Tag.
Ein Fund lautet dann z. B. *„Wenn du Alkohol getrunken hast, bist du am nächsten Morgen im Schnitt 23 % weniger erholt
als an Tagen ohne Alkohol (Energielevel 71 statt 92, 40 Tage).“*

- **Statistik:** Permutationstest (2.000 Mischungen, zweiseitig) je Vergleich, Benjamini-Hochberg-Korrektur über alle
  Vergleiche (q ≤ 0,1), Effekt mindestens 0,3 Standardabweichungen (Cohens d). Ab 14 Tagen je Frage, mindestens 5 Tage je Gruppe.
  Code: `PatternFinder` (Statistik) und `InsightService` (Daten, Texte).
- **Darstellung:** Der stärkste Fund als Punktdiagramm (jeder Tag ein Punkt), weitere Funde als Karten, je Frage der Stand
  („noch 4 Tage“, „kein klarer Zusammenhang“). Die bisherigen Zusammenhänge aus den Körperdaten stehen ebenfalls hier.
- **Dashboard:** Widget *Tages-Check-in* (beantwortet heute, stärkster Fund).
- **Datenschutz:** Fragen und Antworten liegen verschlüsselt (`checkin_questions`, `checkin_answers`) und sind im Datenexport enthalten.

- **Telegram:** Mit `/checkin` oder der Erinnerung am Abend (Profil → Telegram, Standard 21:30) fragt der Bot
  Frage für Frage in einer einzigen Nachricht, die weiterblättert. Geantwortet wird per Knopf: Ja/Nein oder die Zahlen
  der Skala, dazu „Überspringen“ und „Zurück“. Was in der App schon beantwortet ist, fragt er nicht noch einmal; am Ende
  kommt eine Zusammenfassung mit einem Muster. Antworten bis 4 Uhr nachts zählen zum Vortag. `/stop` schaltet auch die
  Erinnerung aus.

Beispieldaten (6 Fragen, 6 Wochen Antworten bis gestern; heute bleibt offen) für ein bestehendes Konto:

```bash
./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.SeedInsights -Dexec.args="--admin"        # erstes Admin-Konto
./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.SeedInsights -Dexec.args="deine@email.de"
```

Hat das Konto schon Schlaf-, HRV- oder Pulswerte, passen sich die Antworten an diese Werte an (Messwerte bleiben unverändert).
Fehlen sie, werden sie aus den Antworten abgeleitet und als „Apple Health“ eingetragen. „Beispieldaten laden“ im Profil und
`SeedDemo` legen den Check-in ebenfalls mit an.

## Kalender verbinden (Termine lesen)

Neben dem Kalender-Abo (Trainingsplan → Kalender) geht es auch andersherum: Unter *Profil → Kalender verbinden* liest
FitTrack den eigenen Kalender – über den geheimen iCal-Link von Google („Privatadresse im iCal-Format“), Apple/iCloud
(„Öffentlicher Kalender“) oder Outlook („Kalender veröffentlichen“) oder eine hochgeladene `.ics`-Datei (bis zu fünf Kalender).

- **Sporttermine** wie „Fußballtraining“, „Yoga“ oder „Lauftreff“ erkennt FitTrack am Titel; sie zählen als Training.
  Alle anderen Termine gelten als belegt (mit 15 Minuten Puffer); ganztägige nur, wenn sie nach Abwesenheit klingen
  (Dienstreise, Urlaub zählt nicht, Krank, Messe …). Trainingszeiten stellt jeder selbst ein (Standard 06:00–21:30).
- **Neue Trainingspläne:** Die KI bekommt die festen Sporttermine und meist vollen Wochentage im Prompt; danach legt FitTrack
  jede Einheit in ein freies Fenster (werktags ab 17 Uhr, am Wochenende ab 9 Uhr) und verschiebt, was nicht passt.
  Der Plan-Generator zeigt, welche Tage laut Kalender meist frei sind („Freie Tage übernehmen“).
- **Bestehende Pläne:** *Kalender abgleichen* auf der Planseite – mit Vorschau. Harte Einheiten kommen nicht auf Tage mit
  Sportterminen oder direkt danach; gibt es keinen Ausweichtag, entfällt die Einheit, weil der Termin als Training zählt.
- **Connect:** Terminvorschläge berücksichtigen den eigenen Kalender und – wenn der Freund seinen Plan teilt – auch seinen
  (nur frei/belegt) und schlagen eine Uhrzeit vor, zu der beide frei sind.
- **Datenschutz und Sicherheit:** Link bzw. Datei liegen verschlüsselt in der Datenbank, Termine nur 30 Minuten im
  Arbeitsspeicher. Abgerufen wird nur über http(s), höchstens 2 MB und nie ins lokale Netz (Schutz vor SSRF;
  `CALENDAR_ALLOW_PRIVATE=true` erlaubt es für eigene Kalenderserver).

## Wetter-Widget

Oben in der App steht das Wetter am eigenen Trainingsort: Symbol, Gradzahl und Ort. Ein Klick öffnet die Vorhersage
– jetzt (mit gefühlter Temperatur und Wind), alle drei Stunden bis morgen und sieben Tage mit Temperaturspanne und
Bewertung fürs Laufen draußen (gut, machbar, eher drinnen). Ohne gespeicherten Ort gibt es dort eine Ortssuche; der Ort
ist derselbe wie für die Wetterprüfung der Trainingspläne. Daten von Open-Meteo (`GET /api/weather/now`, 15 Minuten
zwischengespeichert); `WEATHER_ENABLED=false` blendet das Widget aus.

## Connect: mit Freunden trainieren

- **Verbinden** per Einladungslink oder QR-Code (*Connect → Freund einladen*). Der Link gilt 7 Tage und für eine Person;
  gespeichert ist nur sein HMAC. Eine Suche nach Namen oder E-Mail-Adressen gibt es bewusst nicht.
- **Freigaben** legt jeder für jede Person selbst fest: Trainings & Serie, Trainingsplan (Standard), Energielevel,
  Körperwerte, Ernährung. Nicht Freigegebenes verlässt den Server nicht; Notizen und Beschreibungen bleiben immer privat.
  Ein Profilfoto sehen Freunde nicht (dann erscheinen die Initialen).
- **Gemeinsam trainieren:** FitTrack schlägt Tage der nächsten zwei Wochen vor – frei bei beiden (den Plan des Freundes nur,
  wenn er ihn teilt), am besten mit derselben geplanten Sportart, bei Sport draußen mit dem Wetter am eigenen Ort.
  Nach der Zusage steht die Einheit bei beiden im Plan *Gemeinsame Trainings*, mit Uhrzeit auch im Kalender-Abo.
  Absagen entfernt sie bei beiden wieder.
- **Telegram:** Wer Telegram verbunden hat, bekommt Einladungen mit den Knöpfen *Zusagen*/*Absagen* und erfährt,
  wenn jemand zusagt, absagt oder eine Einladung zum Verbinden annimmt.
- Auf dem Handy erreicht man Connect über das Dashboard-Widget *Gemeinsam trainieren* (die Leiste unten ist voll).

## Favoriten und Essen per Telegram

**Favoriten:** Lebensmittel (mit üblicher Menge) und ganze Mahlzeiten lassen sich mit dem Stern merken – bei der Suche,
an jeder Mahlzeit im Tagebuch und an den Gerichten im Essensplan. Im Tagebuch stehen sie als Karte *Favoriten*; ein Tipp
trägt sie ein (Lieblingsgerichte in ihre Mahlzeit, Lebensmittel passend zur Uhrzeit).

Im Essensplan baut FitTrack sie mit Abwechslung ein (Schalter *Favoriten einbauen*, `FavoriteService`):
- Pro Woche etwa die Hälfte der Lieblingsgerichte (mindestens eins, höchstens vier) – die, die am längsten nicht im Plan waren.
- Der Starttag rückt jede Woche weiter, die Gerichte wandern über die Woche. Portionen werden auf die Kalorien der Mahlzeit skaliert.
- Die KI bekommt die Lieblingslebensmittel als Wunsch („über die Woche verteilt, nicht in jede Mahlzeit“) und die Gerichte
  der Vorwoche, die sie nicht wiederholen soll. Ohne KI setzt der Vorlagen-Generator die Lieblingsgerichte ein.

**Essen per Telegram:** Ein Foto vom Teller oder ein Text („2 Brötchen mit Käse und ein Kaffee“) an den Bot landet direkt
im Ernährungstagebuch. Die Antwort zeigt, was eingetragen wurde und wie viele kcal heute noch offen sind, mit Knöpfen
für *Rückgängig*, eine andere Mahlzeit und *Als Favorit*.
- Erkannt wird mit **Claude Haiku 5.5** (`AI_FOOD_MODEL`, Standard `claude-haiku-5-5`, geringer Aufwand); die Nährwerte rechnet
  der Server. Die Tokens zählen zum Monatslimit des Nutzers (Admin-Bereich: „Essen per Telegram“).
- Fragen und Grüße gehen weiter an den Coach. Haiku prüft nur Texte mit Anzeichen für Essen; `/essen …` erzwingt das Eintragen.
- Fotos brauchen KI-Freigabe und API-Key und werden nicht gespeichert. Ohne KI trägt der Stichwort-Abgleich Texte ein.
- Mahlzeit: aus dem Text („zum Frühstück“), sonst nach Uhrzeit. Bis 4 Uhr nachts zählt der Vortag.

## Krafttraining, Trinken und Rezepte aus dem Kühlschrank

**Krafttraining mit Sätzen** (*Training → Training eintragen*, Sportart Krafttraining, oder beim Abhaken einer
Krafteinheit im Plan): Übungen mit Sätzen, Wiederholungen und Gewicht (0 = Körpergewicht). Wer eine bekannte Übung
wählt, bekommt die Sätze vom letzten Mal vorgeschlagen; „+2,5 kg“ erhöht alle Sätze. Steht im Plan z. B.
„Kniebeugen 3 × 12“, sind die Sätze schon vorbereitet. Unter *Training → Kraft-Fortschritt* zeigt FitTrack je Übung
das geschätzte Maximalgewicht für eine Wiederholung (Epley: Gewicht × (1 + Wdh./30), nur Sätze bis 12 Wiederholungen),
den schwersten Satz und das Volumen. Die Übungen liegen verschlüsselt im Training; der KI-Coach sieht sie mit.

**Trinken und Koffein** (*Ernährung → Tagebuch → Trinken* und Dashboard-Widget „Trinken“): Wasser, Kaffee, Espresso, Tee
usw. mit einem Tipp eintragen. Tagesziel: 30 ml je kg Körpergewicht (mindestens 1,5 l) plus 0,5 l je Trainingsstunde
(absolvierte und für heute geplante Einheiten). Kaffee und Tee zählen mit. Koffein wird summiert; über 400 mg am Tag
(Richtwert der EFSA für gesunde Erwachsene) gibt es eine Warnung. Für koffeinhaltige Getränke ab 15 Uhr oder wenn um
23 Uhr rechnerisch noch mindestens 50 mg wirken (Halbwertszeit 5 Stunden), erscheint ein Hinweis zum Schlaf.
Richtwerte und Grenzen stehen in `service/DrinkService.java`.

**Rezepte aus dem Kühlschrank** (*Ernährung → Kühlschrank*): Vorhandene Zutaten antippen (sie bleiben verschlüsselt
im Profil gespeichert), Mahlzeit wählen, „Rezepte vorschlagen“. FitTrack rechnet aus, was heute noch offen ist
(Tagesziel minus Gegessenes für Kalorien, Eiweiß, Kohlenhydrate und Fett) und gibt der Mahlzeit ihren Anteil davon –
verteilt auf die Mahlzeiten, die heute noch keinen Eintrag haben. Mit KI-Freigabe erfindet Claude drei Gerichte aus den
Zutaten (Structured Output, nur Lebensmittel der Datenbank); sonst wählt FitTrack passende Rezepte aus der
Rezeptdatenbank (mindestens die Hälfte der Zutaten vorhanden) und baut eine „Resteküche“ nur aus Vorhandenem. In beiden
Fällen rechnet der Server die Nährwerte nach, skaliert die Portionen auf das Mahlzeitenziel und markiert Zutaten als
vorhanden, Vorrat (Öl, Brühe, Sojasoße) oder Einkauf. Ist das Kalorienziel schon erreicht, gibt es nur leichte,
eiweißreiche Ideen um 150 kcal. „Ins Tagebuch“ übernimmt ein Rezept mit allen Mengen.

---

## Mahlzeit per Foto

*Ernährung → Hinzufügen → Foto*: Teller fotografieren (auf dem Handy öffnet sich die Kamera) oder ein Bild wählen,
optional einen Hinweis geben („halbe Portion“). Der Browser verkleinert das Foto auf höchstens 1.280 Pixel (meist
150–400 KB), Claude erkennt Gericht, Bestandteile und Mengen. Wie beim Freitext gilt „KI wählt, Server rechnet“:
Erlaubt sind nur Lebensmittel der Datenbank (Structured Output mit `foodId` als Enum), die Nährwerte rechnet der Server.
Die Vorschau zeigt Gericht, Mengen (änderbar) und was nicht zugeordnet werden konnte; gespeichert wird erst nach
„Übernehmen“. Das Foto wird nirgends gespeichert, auch nicht im Log. Die Fotoerkennung braucht KI-Freigabe und
API-Key (ein Stichwort-Abgleich ist bei Bildern nicht möglich); sie zählt zum Tokenbudget (meist 6.000–8.000 Tokens
pro Foto, im Admin-Bereich als „Foto-Erkennung“).

## Trainingsplan und Wetter

Beim Erstellen eines Plans wählt man unter *3. Wo trainierst du?* „Drinnen & draußen“, „Nur draußen“ oder
„Nur drinnen“ und für draußen einen Ort (Suche oder eigener Standort). Wetterdaten kommen von
[Open-Meteo](https://open-meteo.com/) (kostenlos, ohne Key, CC BY 4.0). An Open-Meteo gehen nur auf 0,1° gerundete
Koordinaten (rund 10 km), kein Name und kein Konto; der Ort liegt verschlüsselt im Profil.

Eine Vorhersage gibt es nur für 16 Tage, ein Ziel kann aber Monate entfernt sein. Deshalb drei Stufen:

| Zeitraum | Was FitTrack macht |
|---|---|
| Nächste 7 Tage | Plan wird angepasst. *Drinnen & draußen*: Lauf-, Rad- und Gehen-Einheiten bei schlechtem Wetter nach drinnen (Laufband, Rolle) und zurück, wenn es besser wird. *Nur draußen*: Einheit auf den freien Tag derselben Woche mit dem besten Wetter verschieben (harte Einheiten nicht neben andere harte, nicht vor dem Wettkampf). |
| Tag 8–16 | Nur Anzeige als Tendenz; so weit voraus ist die Vorhersage zu unsicher zum Umplanen. |
| Danach | Erfahrungswerte: Wetter derselben Kalenderwoche in den letzten drei Jahren (ERA5-Archiv von Open-Meteo), z. B. „an 5 von 7 Tagen draußen möglich, Ø 4 °C“. Die KI bekommt sie beim Erstellen je Monat mit; bei „Nur draußen“ warnt FitTrack, wenn viele Wochen erfahrungsgemäß wechselhaft sind. |

Geprüft wird beim Erstellen und Neuplanen, über „Jetzt prüfen“ und automatisch alle 3 Stunden; die Tage rücken also
laufend in die Anpassung nach. Mit verbundenem Telegram kommt eine Nachricht, wenn sich etwas ändert. Erledigte,
ausgelassene und von Hand verschobene Einheiten sowie Wettkämpfe bleiben unverändert. „Schlecht für draußen“ heißt:
Gewitter, Eisregen, kräftiger Regen (Laufen ab 8 mm, Rad ab 4 mm bei mindestens 50 % Wahrscheinlichkeit), Sturmböen
(Laufen ab 65, Rad ab 50 km/h), Hitze ab 32 °C oder Frost ab −8 °C; Rad zusätzlich Schnee. Die Regeln stehen in
`service/WeatherService.java`, die Planlogik in `service/PlanWeatherService.java`. Den Trainingsort eines Plans kann
man in der *Übersicht* ändern, den einer Einheit beim Bearbeiten.

---

## Essensplan per Telegram

FitTrack schickt jedem Nutzer zu seinen Essenszeiten die passende Mahlzeit aus dem aktuellen Essensplan:
Gericht, Zutaten mit Mengen, Kalorien und Nährwerte, formatiert für Telegram.

**Einmal einrichten (Betreiber):**

1. In Telegram **@BotFather** anschreiben, `/newbot` senden und Name sowie Benutzername des Bots festlegen.
2. Den Token, den BotFather nennt, in `~/.fittrack/fittrack.properties` eintragen: `TELEGRAM_BOT_TOKEN=123456789:ABC…`
3. Tomcat neu starten. Im Log steht dann `Telegram: Bot hinterlegt`.

**Nutzen (jeder Nutzer für sich):** *Profil → Telegram → Mit Telegram verbinden*, den Link bzw. QR-Code in Telegram
öffnen und auf **Start** tippen. Danach die Essenszeiten festlegen, „Essensplan per Telegram schicken“ einschalten
und speichern. „Testnachricht schicken“ zeigt sofort, wie eine Mahlzeit aussieht. `/stop` im Chat pausiert die Nachrichten.

**Fragen an den KI-Coach:** Jede andere Nachricht an den Bot beantwortet derselbe KI-Coach wie in der App – mit den
eigenen Trainings-, Körper- und Ernährungsdaten, derselben Admin-Freigabe und demselben Tokenlimit (ohne API-Key der
Demo-Coach). Während Claude arbeitet, zeigt Telegram „schreibt …“. Folgefragen funktionieren, weil FitTrack sich die
letzten Nachrichten 30 Minuten lang merkt (nur im Arbeitsspeicher); `/neu` beginnt ein neues Gespräch, `/hilfe` zeigt
die Befehle. Änderungsvorschläge zum Bestätigen per Klick gibt es nur in der App; in Telegram nennt der Coach, wo man
die Änderung macht. Höchstens 20 Fragen in 10 Minuten.

Gut zu wissen:

- Nachrichten kommen nur, solange FitTrack läuft. War es zur Essenszeit aus, wird bis zu 30 Minuten nachgeholt.
- Uhrzeiten gelten in der Zeitzone des Servers. Jede Mahlzeit geht pro Tag höchstens einmal hinaus.
- Gibt es für heute keinen Essensplan, kommt ein Hinweis, höchstens einmal pro Woche.
- Der Verbindungslink gilt 15 Minuten und einmal; gespeichert wird nur sein HMAC, die Chat-ID liegt verschlüsselt vor.
- Der Bot-Token verlässt den Server nur in Richtung Telegram und steht in keinem Log. Die Nachrichten selbst laufen
  über die Server von Telegram und sind dort nicht Ende-zu-Ende-verschlüsselt; deshalb schaltet jeder Nutzer die Funktion selbst ein.
- FitTrack holt neue Nachrichten an den Bot per Long-Polling ab (`getUpdates`, Fragen kommen sofort an), statt sie
  sich zustellen zu lassen (Webhook): Ein Webhook bräuchte eine öffentlich erreichbare HTTPS-Adresse. Deshalb darf
  derselbe Bot-Token nicht gleichzeitig in einer zweiten FitTrack-Installation laufen.

---

## Sicherung und Datenübernahme

Datenbank und Master-Key gehören immer zusammen gesichert. Das Werkzeug kopiert beides und darf laufen,
während Tomcat läuft (ein einfaches `cp` der `.db`-Datei würde die jüngsten Änderungen aus der WAL-Datei verlieren):

```bash
tools/backup.sh                     # nach ~/.fittrack/backups/JJJJMMTT-HHMMSS/
tools/backup.sh /pfad/zum/ziel      # in einen eigenen, leeren Ordner
```

Die Daten der Node-Version lassen sich samt ihrem Master-Key übernehmen (Tomcat vorher stoppen):

```bash
./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.ImportNodeData \
       "-Dexec.args=\"/pfad/zum/Node-Projekt\""
```

Das Node-Projekt bleibt unverändert, vorhandene Java-Daten werden vorher gesichert. Sind schon Konten in der
Java-Datenbank, bricht das Werkzeug ab; `--force` hinter dem Pfad ersetzt sie.
Zurückspielen einer Sicherung und alle Einzelheiten: [docs/betrieb.md](docs/betrieb.md).

---

## Dokumentation

| Datei | Inhalt |
|---|---|
| [docs/openapi.yaml](docs/openapi.yaml) | API-Referenz mit allen 109 Endpunkten (OpenAPI 3.0), anzusehen z. B. in editor.swagger.io |
| [docs/architektur-entscheidungen.md](docs/architektur-entscheidungen.md) | Warum Servlets ohne Framework, SQLite mit Schreibsperre, `ObjectNode`, SDK, Streaming mit Lebenszeichen |
| [docs/filterkette.md](docs/filterkette.md) | Der Weg einer Anfrage durch die neun Filter, mit Diagrammen |
| [docs/betrieb.md](docs/betrieb.md) | HTTPS und Reverse Proxy (`RemoteIpValve`), Sicherung, Datenübernahme, Protokoll, Umstieg auf Tomcat 10/11 |

---

## Aufbau

Schichten wie im Original: **Servlets** (Eingaben prüfen) → **Services** (Fachlogik) → **Repositories**
(JDBC mit PreparedStatements, Ver-/Entschlüsselung).

```
fittrack-java/
├── pom.xml, mvnw, .mvn/              Maven-Projekt (WAR, Java 17, servlet-api „provided“)
├── frontend/                         HTML/CSS/JS – maßgebliche Quelle des Frontends, baut nach src/main/webapp
├── docs/                             API-Referenz (OpenAPI), Architektur-Entscheidungen, Filterkette, Betrieb
├── tools/                            e2e.sh (Prüfung am laufenden Tomcat), backup.sh, Node-Skripte für die Referenzdaten
├── .github/workflows/ci.yml          baut und testet bei jedem Push (Java 17 und 21)
└── src/
    ├── main/java/de/fittrack/
    │   ├── config/                   AppConfig (~/.fittrack + Umgebungsvariablen), Modellpreise
    │   ├── web/listener/             AppLifecycleListener: Start, Sitzungen aufräumen, sauberes Herunterfahren
    │   ├── web/filter/               LocalOnly, SecurityHeaders (CSP), ApiBase, Session, Csrf, Auth, RateLimit, Admin
    │   ├── web/servlet/              Health, Auth, Profile, Avatar, Telegram, Body, Training, Nutrition, Ai, Admin, ApiNotFound
    │   ├── web/support/              ApiServlet (Router, PATCH, Fehler → JSON), NdjsonStream, Cookies
    │   ├── domain/                   Konstanten und Datumsfunktionen (aus shared/), AvatarCatalog (Merkmale und Objekte)
    │   ├── lib/                      Crypto, Json (Zahlenformat wie JavaScript), Validate, HttpError, Ics, Js
    │   ├── db/                       Database: Verbindungspool, Transaktionen, Schema, Migration
    │   ├── repository/               Nutzer, Sitzungen, Messwerte, Pläne, Trainings, Ernährung, KI-Nutzung, Einstellungen, Profilbild
    │   ├── service/                  Berechnungen, Analysen, Dashboard, Ernährung, Training, Essenspläne, Health-Import, KI-Zugang,
    │   │                             Profilbild und Serien (AvatarService, Streaks)
    │   ├── service/ai/               Claude (SDK), Schemas, Validatoren, Vorlagen-Generatoren, Coach (Tools, Demo-Chat)
    │   ├── service/food/             Lebensmittel: deutsche Datenbank, USDA, Übersetzung der Suchbegriffe
    │   ├── service/telegram/         Essensplan per Telegram: Bot-API, Verbinden, Zeitplan, Nachrichtentexte
    │   └── cli/                      SeedDemo, MakeAdmin, Backup, ImportNodeData
    ├── main/resources/               schema.sql, constants.json, food/ (Lebensmittel, Rezepte, Wörterbuch)
    ├── main/webapp/                  gebautes Frontend + WEB-INF/web.xml (Filter-Reihenfolge, Fehlerseite)
    └── test/                         JUnit 5 (162 Tests) mit Embedded Tomcat und nachgebauten APIs
```

Die Filter-Reihenfolge steht in `web.xml`, weil sie bei `@WebFilter` laut Spezifikation nicht festgelegt ist.

---

## Tests

`./mvnw test` führt 162 Tests aus. Jede Testklasse läuft in einer eigenen JVM mit eigenem Master-Key und
eigener Datenbank. Umgebungsvariablen wie ein echter API-Key werden ignoriert, es geht keine Anfrage nach außen.

| Testklasse | Inhalt (Port von …) |
|---|---|
| `GoldenMasterTest` | Byte-Vergleich mit dem Node-Original: 600 Trainingspläne + Prüfung, 45 Essenspläne, Kalorienziele, Energielevel, Fitnessalter, .ics, Lebensmittelsuche |
| `CalculationsTest` | `calculations.test.js` |
| `GeneratorsTest` | `generators.test.js` (Vorlagen-Generatoren, Plan-Validatoren) |
| `IcsTest` | `ics.test.js` |
| `CryptoTest` | `crypto.test.js` + Entschlüsseln von Werten und Prüfen von Passwort-Hashes aus dem Original |
| `ApiTest`, `AuthApiTest`, `AiApiTest`, `RateLimitTest` | `api.test.js`: Mandantentrennung, CSRF, Cookie, keine Klartextdaten, Konto löschen, KI-Freigabe, Admin, Demo-Coach, Filter |
| `ClaudeApiTest` | `claude.test.js` gegen eine nachgebaute Claude API (SSE-Streaming) |
| `UsdaApiTest` | `usda.test.js` gegen einen nachgebauten USDA-Server |
| `CliTest` | Demo-Daten und Admin-Werkzeug |
| `DataToolsTest` | Sicherung und Übernahme der Node-Daten (falscher Schlüssel, vorhandene Konten, Einstellungen bleiben) |
| `FeaturesApiTest`, `SecurityApiTest`, `LoginLimitTest`, `RobustnessTest`, `NdjsonStreamTest`, `TotpTest` | Erweiterungen, Zwei-Faktor-Anmeldung, Limits pro Konto, Transaktionen, Streaming und Abbruch |
| `TelegramCoachTest` | Fragen an den KI-Coach über Telegram (nachgebaute Claude- und Bot-API): Antwort mit Formatierung, ohne Vorschlagskarten, Gesprächsverlauf und `/neu`, Freigabe, Fehler, fremde Chats |
| `TelegramApiTest` | Essensplan per Telegram gegen eine nachgebaute Bot-API: Verbinden per Einmal-Link, Versand zur Essenszeit (genau einmal, Nachholfrist), `/stop`, blockierter Bot, Maskierung der Texte |
| `StrengthApiTest`, `DrinksApiTest`, `FridgeApiTest` | Krafttraining (Sätze, „letztes Mal“, 1RM, Plan-Einheiten), Trinkziel und Koffein-Hinweise, Kühlschrank-Rezepte nach offenen Nährwerten (Claude-Variante in `ClaudeApiTest`) |
| `WeatherApiTest` | Trainingsort und Wetter gegen ein nachgebautes Open-Meteo: drinnen bei Gewitter und zurück, Verschieben bei „nur draußen“, Tendenz ab Tag 8, von Hand verschobene Einheiten, Erfahrungswerte, Ortssuche, Fehler. Fotoerkennung (Bild an Claude, Prüfungen) in `ClaudeApiTest` |
| `AvatarApiTest`, `StreaksTest`, `AvatarCatalogTest` | Profilbild: Avatar speichern, Foto-Prüfung (nur echte Bilder), Objekte per Serie und für Admins, Serien aus Kalendertagen, Abgleich mit dem Frontend |

Die Referenzdaten (`src/test/resources/node-golden.json`, `node-crypto-vectors.json`) wurden mit den Skripten in
`tools/` aus dem Original erzeugt, z. B. `node tools/node-golden.mjs "file:///pfad/zum/Original" > src/test/resources/node-golden.json`.

---

## Unterschiede zum Original

| Bereich | Original (Node.js) | Java-Version |
|---|---|---|
| Laufzeit | Express, Router, Middleware | Tomcat 9: `@WebServlet`, `@WebFilter`, `@WebListener` |
| Adresse | `http://localhost:3000/` (Root) | `http://localhost:8080/fittrack-java/`. Frontend-URLs relativ, Cookie-Pfad `/fittrack-java` |
| Konfiguration | `.env` im Projekt | `~/.fittrack/fittrack.properties` außerhalb der WAR, Umgebungsvariablen haben Vorrang |
| Datenbank | `server/data/fittrack.db` | `~/.fittrack/fittrack.db` (übersteht Neu-Deployen) |
| Erreichbarkeit | lauscht nur auf 127.0.0.1 | Tomcat lauscht im ganzen Netz, deshalb `LocalOnlyFilter` (abschaltbar mit `LOCAL_ONLY=false`) |
| SQLite | eine synchrone Verbindung | Verbindungspool, WAL, `BEGIN IMMEDIATE`, Transaktion pro Thread (Tomcat bedient Anfragen parallel) |
| Streaming (NDJSON) | Abbruch sofort über `res.on('close')` | Abbruch wird beim nächsten Schreiben erkannt, deshalb alle 5 s eine Leerzeile (das Frontend ignoriert sie) |
| scrypt | `node:crypto` | BouncyCastle, höchstens 2 Berechnungen gleichzeitig (128 MB je Hash). Format identisch |
| Claude | TypeScript-SDK | offizielles Java-SDK (`com.anthropic:anthropic-java` 3.6.0). Die WAR wird dadurch ca. 64 MB groß |
| Statusabfrage | – | neu: `GET /api/health` (ohne Anmeldung, prüft die Datenbank) |
| Unbekannte Seiten | „Cannot GET …“ | eigene `404.html` (ohne Server-Version) |
| Admin-/Seed-Skript | `npm run admin`, `npm run seed` | Java-Programme über den Maven Wrapper (siehe oben) |
| Seed | gibt den Demo-Nutzer vor dem Plan frei | gibt erst danach frei: Seeden ruft nie die kostenpflichtige KI auf. Passwörter werden nicht ausgegeben |
| Dev-Server | Port 8080 → Backend 3000 | Port 8081 → Tomcat 8080 |
| Tests | `node:test`, Fake-Client, `fetch`-Ersatz | JUnit 5, Embedded Tomcat, nachgebaute HTTP-Server. Der „API-Fehler“-Test nutzt eine HTTP-400-Antwort |
| Nicht portiert | `npm run sample:health` | Node-Skript für eine Beispiel-Exportdatei. Die fertige ZIP liegt im Original unter `beispieldaten/` |

**Datenübernahme:** Das Verschlüsselungsformat ist identisch (HKDF-Ableitung, Bindung an Tabelle und Nutzer,
`v1.<iv>.<tag>.<daten>`, scrypt-Format, HMAC-Suchindex). Eine Datenbank des Originals ist mit ihrem alten
Master-Key also auch hier lesbar. Das Werkzeug `ImportNodeData` übernimmt beides
(siehe [Sicherung und Datenübernahme](#sicherung-und-datenübernahme)).

## Bekannte Grenzen

- „Passwort vergessen“ geht nur mit einem Wiederherstellungscode, es gibt keinen E-Mail-Versand.
- Wie im Original: USDA liefert nur englische Namen, KI-Essenspläne nutzen nur die deutsche Lebensmitteldatenbank.
- Lokales Projekt ohne HTTPS. Für einen Betrieb hinter einem Reverse Proxy sind `SECURE_COOKIES=true`,
  `LOCAL_ONLY=false` und Tomcats `RemoteIpValve` nötig, sonst teilen sich alle Nutzer ein Login-Limit
  (Anleitung in [docs/betrieb.md](docs/betrieb.md)).
- Die WAR ist für Tomcat 9 (`javax.servlet`) gebaut. Für Tomcat 10/11 siehe
  [docs/betrieb.md](docs/betrieb.md#umstieg-auf-tomcat-10-oder-11-jakarta).
- Rate-Limits zählen im Arbeitsspeicher und beginnen nach einem Neustart von vorn (wie im Original).
- Alle Werte sind Schätzungen und keine medizinische Beratung.
