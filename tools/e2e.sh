#!/usr/bin/env bash
# =====================================================================
# FitTrack – End-to-End-Prüfung gegen einen laufenden Tomcat (Verbesserung 3)
#
#   tools/e2e.sh                         # http://localhost:8080/fittrack-java
#   tools/e2e.sh http://127.0.0.1:9090/fittrack-java
#
# Spielt die Anfragen eines Browsers mit curl nach: Registrierung, Pläne, Einheiten,
# Ernährung, Auswertungen, Sicherheit, Fehlerseiten, Header und Caching.
# Legt ein eigenes Testkonto an (e2e-<Zeitstempel>@test.local) und löscht es am Ende wieder.
# Braucht nur bash, curl und python3. Exit-Code 0 = alles bestanden.
# =====================================================================
set -u
BASE="${1:-http://localhost:8080/fittrack-java}"
API="$BASE/api"
JAR="$(mktemp)"
OUT="$(mktemp)"
HDR="$(mktemp)"
EMAIL="e2e-$(date +%s)@test.local"
PASSWORD="e2e-Passwort-123"
PASS=0
FAIL=0
trap 'rm -f "$JAR" "$OUT" "$HDR"' EXIT

ok()   { PASS=$((PASS + 1)); printf '  \033[32m✓\033[0m %s\n' "$1"; }
bad()  { FAIL=$((FAIL + 1)); printf '  \033[31m✗\033[0m %s\n' "$1"; [ -s "$OUT" ] && head -c 300 "$OUT" | sed 's/^/      /' && echo; }
section() { printf '\n\033[1m%s\033[0m\n' "$1"; }

# req METHODE PFAD [JSON] → Status in $STATUS, Body in $OUT, Header in $HDR
req() {
  local method="$1" path="$2" body="${3:-}"
  local args=(-s -o "$OUT" -D "$HDR" -w '%{http_code}' -X "$method" -b "$JAR" -c "$JAR" -H "Origin: ${BASE%/fittrack-java*}")
  [ -n "$body" ] && args+=(-H 'Content-Type: application/json' --data "$body")
  STATUS=$(curl "${args[@]}" "$API$path")
}
# json AUSDRUCK → Wert aus $OUT (Python-Ausdruck über d)
json() { python3 -c "import json,sys; d=json.load(open('$OUT')); print($1)" 2>/dev/null; }
# ndjson TYP AUSDRUCK → Wert aus dem ersten Ereignis des Typs
ndjson() { python3 -c "
import json
for line in open('$OUT'):
    line=line.strip()
    if not line: continue
    e=json.loads(line)
    if e.get('type')=='$1':
        d=e; print($2); break" 2>/dev/null; }
expect() { [ "$STATUS" = "$1" ] && ok "$2" || bad "$2 (erwartet $1, war $STATUS)"; }
header() { grep -i "^$1:" "$HDR" | head -1 | cut -d' ' -f2- | tr -d '\r'; }

TODAY=$(date +%F)

section "Erreichbarkeit"
req GET /health
expect 200 "GET /api/health"
[ "$(json "d['database']")" = "ok" ] && ok "Datenbank erreichbar" || bad "Datenbank erreichbar"
[ -n "$(json "d['version']")" ] && ok "Version $(json "d['version']") (Build $(json "d['buildTime']"))" || bad "Version in /api/health"
[ "$(header cache-control)" = "no-store" ] && ok "API: Cache-Control no-store" || bad "API: Cache-Control no-store"
[[ "$(header permissions-policy)" == *"camera=(self)"* ]] && ok "Permissions-Policy gesetzt" || bad "Permissions-Policy gesetzt"
[[ "$(header content-security-policy)" == *"script-src 'self'"* ]] && ok "Content-Security-Policy gesetzt" || bad "Content-Security-Policy"

section "Registrierung und Anmeldung"
req POST /auth/register "{\"name\":\"E2E Test\",\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\",\"birthDate\":\"1994-04-04\",\"sex\":\"female\",\"heightCm\":168,\"weightKg\":62.5,\"activityLevel\":\"light\",\"nutritionGoal\":\"maintain\",\"consent\":true}"
expect 201 "Registrierung"
[ "$(json "len(d['recoveryCodes'])")" = "8" ] && ok "8 Wiederherstellungscodes" || bad "8 Wiederherstellungscodes"
grep -qi "^set-cookie:.*HttpOnly.*SameSite=Strict" "$HDR" && ok "Sitzungs-Cookie HttpOnly + SameSite=Strict" || bad "Sitzungs-Cookie"
grep -qi "^set-cookie:.*Max-Age=" "$HDR" && ok "Cookie mit Max-Age" || bad "Cookie mit Max-Age"
req GET /auth/me
[ "$(json "d['user']['email']")" = "$EMAIL" ] && ok "GET /auth/me" || bad "GET /auth/me"
req PUT /profile '{"name":"X"}'
expect 200 "PUT mit gleicher Herkunft erlaubt"
STATUS=$(curl -s -o "$OUT" -w '%{http_code}' -X PUT -b "$JAR" -H 'Content-Type: application/json' -H 'Origin: https://evil.example' --data '{"name":"Y"}' "$API/profile")
expect 403 "PUT von fremder Herkunft abgelehnt"
STATUS=$(curl -s -o "$OUT" -w '%{http_code}' -X PUT -b "$JAR" -H 'Content-Type: application/json' -H 'Sec-Fetch-Site: cross-site' --data '{"name":"Y"}' "$API/profile")
expect 403 "Sec-Fetch-Site: cross-site abgelehnt"

section "Training"
req POST /training/plans/generate "{\"goal\":\"10k\",\"level\":\"beginner\",\"startDate\":\"$TODAY\",\"days\":[0,2,4,5],\"weeks\":8}"
expect 200 "Plan generieren (Stream)"
PLAN=$(ndjson result "d['plan']['id']")
[ -n "$PLAN" ] && ok "Plan $PLAN mit $(ndjson result "len(d['plan']['sessions'])") Einheiten" || bad "Plan im Stream"
SESSION=$(ndjson result "d['plan']['sessions'][0]['id']")
req GET "/training/plans/$PLAN"
expect 200 "Plan laden"
req PATCH "/training/sessions/$SESSION" '{"status":"done","actual":{"durationMin":30,"feeling":4}}'
expect 200 "Einheit abhaken"
req PATCH "/training/sessions/$SESSION" '{"status":"done"}'
req GET "/training/workouts?from=2000-01-01"
[ "$(json "sum(1 for w in d['workouts'] if w.get('sessionId')==$SESSION)")" = "1" ] && ok "Doppelt abgehakt → ein Training" || bad "Doppelt abgehakt → ein Training"
req GET "/training/plans/$PLAN/calendar.ics"
expect 200 "Kalenderdatei"
grep -q "BEGIN:VEVENT" "$OUT" && ok "Kalenderdatei enthält Termine" || bad "Kalenderdatei enthält Termine"
req POST /profile/calendar
TOKEN=$(json "d['token']")
STATUS=$(curl -s -o "$OUT" -w '%{http_code}' "$API/calendar/$TOKEN.ics")
expect 200 "Kalender-Abo ohne Cookie"
STATUS=$(curl -s -o "$OUT" -w '%{http_code}' "$API/calendar/falsch-falsch-falsch-falsch-1234.ics")
expect 404 "Kalender-Abo mit falschem Token"
req POST "/training/plans/$PLAN/replan" '{}'
expect 200 "Plan neu planen (Stream)"
[ -n "$(ndjson result "d['plan']['replans'][0]['at']")" ] && ok "Neuplanung gespeichert" || bad "Neuplanung gespeichert"

section "Körperdaten und Auswertungen"
req POST /metrics "{\"date\":\"$TODAY\",\"type\":\"resting_hr\",\"value\":54}"
expect 201 "Ruhepuls eintragen"
for p in "/analytics/energy" "/analytics/fitness-age" "/analytics/zones" "/analytics/load" "/analytics/insights" "/analytics/weight-forecast" "/analytics/race-prediction?goal=10k" "/dashboard"; do
  req GET "$p"; expect 200 "GET $p"
done
req GET /dashboard
[ -n "$(json "d['briefing']['text']")" ] && ok "Dashboard mit Kurzmeldung" || bad "Dashboard mit Kurzmeldung"
req GET /analytics/zones
[ "$(json "d['method']")" = "karvonen" ] && ok "Pulszonen nach Karvonen" || bad "Pulszonen nach Karvonen"

section "Ernährung"
req POST /nutrition/parse '{"text":"Zwei Eier und 200 g Skyr"}'
[ "$(json "len(d['items'])")" = "2" ] && ok "Freitext erkannt: $(json "', '.join(i['name'] for i in d['items'])")" || bad "Freitext erkannt"
req POST /nutrition/log "{\"date\":\"$TODAY\",\"meal\":\"breakfast\",\"foodRef\":\"mock:haferflocken\",\"grams\":60}"
expect 201 "Tagebucheintrag"
req GET /nutrition/foods/recent
[ "$(json "d['foods'][0]['ref']")" = "mock:haferflocken" ] && ok "Zuletzt verwendet" || bad "Zuletzt verwendet"
req POST /nutrition/meal-plans/generate "{\"startDate\":\"$TODAY\",\"diet\":\"vegetarian\"}"
MEAL=$(ndjson result "d['plan']['id']")
req GET "/nutrition/meal-plans/$MEAL/shopping-list"
[ "$(json "d['itemCount'] > 0")" = "True" ] && ok "Einkaufsliste mit $(json "d['itemCount']") Zutaten" || bad "Einkaufsliste"

section "Krafttraining, Trinken, Kühlschrank"
req POST /training/workouts "{\"date\":\"$TODAY\",\"sport\":\"strength\",\"durationMin\":50,\"exercises\":[{\"name\":\"Kniebeuge\",\"sets\":[{\"reps\":5,\"weightKg\":100},{\"reps\":5,\"weightKg\":100}]}]}"
expect 201 "Krafttraining mit Sätzen gespeichert"
req GET /training/strength
[ "$(json "d['exercises'][0]['best']['e1rmKg']")" = "116.7" ] && ok "Kraft-Fortschritt: 1RM 116,7 kg (Epley)" || bad "Kraft-Fortschritt"
req POST /training/workouts "{\"date\":\"$TODAY\",\"sport\":\"run\",\"durationMin\":30,\"exercises\":[{\"name\":\"X\",\"sets\":[{\"reps\":5}]}]}"
expect 400 "Sätze nur beim Krafttraining"
req POST /nutrition/drinks "{\"date\":\"$TODAY\",\"kind\":\"coffee\",\"time\":\"18:00\"}"
expect 201 "Kaffee eingetragen"
[ "$(json "d['caffeineMg']")" = "90" ] && [ "$(json "any(h['level']=='warning' for h in d['hints'])")" = "True" ] && ok "Koffein-Hinweis am Abend" || bad "Koffein-Hinweis"
req POST /nutrition/drinks "{\"date\":\"$TODAY\",\"kind\":\"bier\"}"
expect 400 "Unbekanntes Getränk abgelehnt"
req POST /nutrition/fridge/suggest "{\"date\":\"$TODAY\",\"meal\":\"dinner\",\"fridge\":[\"haehnchenbrust\",\"reis\",\"brokkoli\",\"paprika\"]}"
expect 200 "Kühlschrank-Rezepte"
[ "$(json "len(d['recipes']) > 0 and d['target']['kcal'] > 0")" = "True" ] && ok "$(json "len(d['recipes'])") Rezepte für $(json "d['target']['kcal']") kcal ($(json "d['source']"))" || bad "Kühlschrank-Rezepte"
req GET /nutrition/fridge
[ "$(json "len(d['saved']['items'])")" = "4" ] && ok "Kühlschrank gespeichert" || bad "Kühlschrank gespeichert"

section "Mahlzeit per Foto, Trainingsort und Wetter"
FOTO=$(python3 -c "
import base64, struct, zlib
w, h = 320, 240
rows = b''.join(b'\x00' + bytes([200, 160, 90]) * w for _ in range(h))
def chunk(kind, data): return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data) & 0xffffffff)
png = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(rows)) + chunk(b'IEND', b'')
print('data:image/png;base64,' + base64.b64encode(png).decode())")
req POST /nutrition/photo "{\"image\":\"$FOTO\"}"
expect 403 "Fotoerkennung ohne KI-Freigabe gesperrt"
req PUT /weather/location '{"name":"Nirgendwo","lat":123,"lon":0}'
expect 400 "Ungültiger Ort abgelehnt"
req PUT /weather/location '{"name":"Leipzig","lat":51.33962,"lon":12.37129}'
[ "$(json "d['location']['lat']")" = "51.34" ] && ok "Ort gespeichert, auf rund 1 km gerundet" || bad "Ort speichern"
req POST /training/plans/generate "{\"goal\":\"5k\",\"level\":\"beginner\",\"startDate\":\"$TODAY\",\"days\":[1,3,5],\"weeks\":6,\"environment\":\"indoor\"}"
INDOOR=$(ndjson result "d['plan']['id']")
[ "$(ndjson result "all(s.get('place') == 'indoor' for s in d['plan']['sessions'] if s['sport'] == 'run')")" = "True" ] && ok "Plan „nur drinnen“: Läufe aufs Laufband" || bad "Plan nur drinnen"
req POST "/training/plans/$INDOOR/weather" '{}'
expect 400 "Drinnen-Plan braucht kein Wetter"
req POST /training/plans/generate "{\"goal\":\"5k\",\"level\":\"beginner\",\"startDate\":\"$TODAY\",\"days\":[1,3,5],\"environment\":\"balkon\"}"
expect 400 "Unbekannter Trainingsort abgelehnt"
req DELETE /weather/location
req GET /weather/location
[ "$(json "d['location']")" = "None" ] && ok "Ort gelöscht" || bad "Ort löschen"
req DELETE "/training/plans/$INDOOR"
expect 200 "Drinnen-Plan gelöscht"

section "Profilbild"
req GET /avatar
[ "$(json "len(d['items'])")" = "13" ] && ok "13 Avatar-Objekte, Serien: $(json "d['streaks']['nutrition']['current']") Tage, $(json "d['streaks']['training']['current']") Wochen" || bad "GET /avatar"
req PUT /avatar '{"mode":"avatar","hair":"curly","background":"mint"}'
[ "$(json "d['user']['avatar']['hair']")" = "curly" ] && ok "Avatar gespeichert" || bad "Avatar speichern"
req PUT /avatar '{"skin":"gruen"}'
expect 400 "Unbekannte Hautfarbe abgelehnt"
req PUT /avatar '{"items":{"headwear":"crown"}}'
expect 403 "Gesperrtes Objekt abgelehnt"
PNG=$(python3 -c "
import base64, struct, zlib
w = h = 64
rows = b''.join(b'\x00' + bytes([120, 160, 220]) * w for _ in range(h))
def chunk(kind, data): return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data) & 0xffffffff)
png = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(rows)) + chunk(b'IEND', b'')
print('data:image/png;base64,' + base64.b64encode(png).decode())")
req PUT /avatar/photo "{\"image\":\"$PNG\"}"
[ "$(json "d['user']['avatar']['mode']")" = "photo" ] && ok "Foto hochgeladen" || bad "Foto hochladen"
req GET /avatar/photo
expect 200 "Foto abrufen"
[ "$(header content-type)" = "image/png" ] && ok "Foto als image/png" || bad "Foto als image/png"
[ "$(header cache-control)" = "no-store" ] && ok "Foto: Cache-Control no-store" || bad "Foto: no-store"
req PUT /avatar/photo '{"image":"data:image/png;base64,PHN2ZyBvbmxvYWQ9YWxlcnQoMSk+"}'
expect 400 "Text als Bild abgelehnt"
req DELETE /avatar/photo
[ "$(json "d['user']['avatar']['mode']")" = "initials" ] && ok "Foto gelöscht" || bad "Foto löschen"
req GET /avatar/photo
expect 404 "Kein Foto mehr vorhanden"

section "Telegram"
req GET /telegram
[ "$(json "'available' in d and 'times' in d")" = "True" ] && ok "Telegram-Stand (Bot eingerichtet: $(json "d['available']"))" || bad "GET /telegram"
req PUT /telegram '{"times":{"lunch":"13:15","snack":null}}'
[ "$(json "d['times']['lunch']")" = "13:15" ] && ok "Essenszeiten gespeichert" || bad "Essenszeiten speichern"
req PUT /telegram '{"times":{"lunch":"25:99"}}'
expect 400 "Ungültige Uhrzeit abgelehnt"
req PUT /telegram '{"enabled":true}'
expect 400 "Einschalten ohne Verbindung abgelehnt"

section "Sicherheit"
req GET /profile/security
[ "$(json "d['recoveryCodes']['remaining']")" = "8" ] && ok "Sicherheitsübersicht" || bad "Sicherheitsübersicht"
req POST /profile/totp/setup "{\"password\":\"$PASSWORD\"}"
[[ "$(json "d['otpauthUrl']")" == otpauth://totp/* ]] && ok "TOTP-Einrichtung startet" || bad "TOTP-Einrichtung"
req GET /profile/export
for key in avatar telegram drinks bodyMetrics trainingPlans workouts foodLog mealPlans security; do
  [ "$(json "'$key' in d")" = "True" ] && ok "Export enthält $key" || bad "Export enthält $key"
done

section "Statische Dateien und Fehlerseiten"
STATUS=$(curl -s -o "$OUT" -D "$HDR" -w '%{http_code}' "$BASE/")
expect 200 "Startseite"
[ "$(header cache-control)" = "no-cache" ] && ok "index.html: no-cache" || bad "index.html: no-cache"
APPJS=$(grep -o 'js/app\.[0-9a-f]*\.js' "$OUT" | head -1)
STATUS=$(curl -s -o /dev/null -D "$HDR" -w '%{http_code}' -H 'Accept-Encoding: br, gzip' "$BASE/$APPJS")
expect 200 "$APPJS"
[[ "$(header cache-control)" == *immutable* ]] && ok "Skript: ein Jahr, immutable" || bad "Skript: immutable"
[[ "$(header content-encoding)" =~ ^(br|gzip)$ ]] && ok "Skript komprimiert ($(header content-encoding))" || bad "Skript komprimiert"
STATUS=$(curl -s -o "$OUT" -w '%{http_code}' "$BASE/sw.js")
expect 200 "Service Worker"
STATUS=$(curl -s -o "$OUT" -w '%{http_code}' -X DELETE "$BASE/css/style.css")
expect 405 "DELETE auf statische Datei"
grep -qi tomcat "$OUT" && bad "Fehlerseite ohne Server-Version" || ok "Fehlerseite ohne Server-Version"
STATUS=$(curl -s -o "$OUT" -w '%{http_code}' "$BASE/gibt-es-nicht.html")
expect 404 "Unbekannte Seite"
grep -qi tomcat "$OUT" && bad "404-Seite ohne Server-Version" || ok "404-Seite ohne Server-Version"

section "Aufräumen"
req POST /profile/delete "{\"password\":\"$PASSWORD\"}"
expect 200 "Testkonto gelöscht"
req GET /profile
expect 401 "Nach dem Löschen abgemeldet"

printf '\n%s bestanden, %s fehlgeschlagen\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ]
