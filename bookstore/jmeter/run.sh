#!/bin/zsh
# Headless run of the movies80 RAG load test, producing a live HTML dashboard.
# Usage:
#   ./run.sh                       # defaults: 2 threads, 60 s
#   ./run.sh 8 120                 # 8 threads for 120 s
#   ./run.sh 4 300 report-dir      # custom report output directory
#
# Every request fires GET /api/rag/movies80?query=<random dictionary word>.
# The bookstore app must be running on localhost:8080.
set -euo pipefail

cd "$(dirname "$0")"

THREADS="${1:-2}"
DURATION="${2:-60}"
REPORT_DIR="${3:-./report-$(date +%Y%m%d-%H%M%S)}"
RESULTS="./results-$(date +%Y%m%d-%H%M%S).jtl"

rm -rf "$REPORT_DIR"
rm -f "$RESULTS"

jmeter -n -t movies80-test-plan.jmx \
    -Jthreads="$THREADS" \
    -Jduration="$DURATION" \
    -JdictionaryPath=dictionary.txt \
    -l "$RESULTS" \
    -e -o "$REPORT_DIR"

echo "Results: $RESULTS"
echo "Dashboard: $REPORT_DIR/index.html"
