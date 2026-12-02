#!/usr/bin/env bash
# =====================================================================
# FitTrack – Sicherung von Datenbank und Master-Key (Verbesserung 9)
#
#   tools/backup.sh                  # nach ~/.fittrack/backups/<Zeitstempel>/
#   tools/backup.sh /pfad/zum/ziel   # in einen eigenen (leeren) Ordner
#
# Darf laufen, während Tomcat läuft: Die Datenbank wird mit „VACUUM INTO“ kopiert, also inklusive
# der Änderungen, die noch in fittrack.db-wal stehen. Die Sicherung enthält den Master-Key und
# ist deshalb nur für den eigenen Benutzer lesbar. Details: docs/betrieb.md
# =====================================================================
set -euo pipefail
cd "$(dirname "$0")/.."
if [ $# -gt 0 ]; then
  exec ./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.Backup "-Dexec.args=\"$1\""
fi
exec ./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.Backup
