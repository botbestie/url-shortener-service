#!/usr/bin/env bash
#
# Local engineering smoke test for the public redirect endpoint (GET /{shortCode}).
# This is NOT a production capacity/load benchmark - see docs/performance-validation.md
# for the full framing and how to read the output.
#
# Requires: the app running and reachable at BASE_URL, curl, python3 (to parse JSON
# responses without adding a jq dependency), and ApacheBench (`ab`) on PATH.
#
# Usage:
#   ./scripts/performance-smoke-test.sh
#   BASE_URL=http://localhost:8080 REQUESTS=20 CONCURRENCY=5 ./scripts/performance-smoke-test.sh
#
# Exit codes: non-zero only for genuine execution failures (missing tools, app
# unreachable, setup requests failing) - NOT for the redirect requests themselves
# being slow or reporting non-2xx status in ab's own summary output.
#
# Request sizing: GET /{shortCode} is anonymous (IP-keyed) and rate-limited to
# RATE_LIMIT_ANONYMOUS_PER_MINUTE (default 30/min, see application.yml). REQUESTS
# defaults to a value comfortably under that limit specifically so Scenario A/B
# measure genuine redirect-path latency, not the latency of getting a 429. A separate,
# explicitly-labeled burst scenario (Scenario C) intentionally exceeds the limit to
# prove the rate limiter actually engages under load - that's a real, useful signal
# in its own right, just a different one than "how fast is a redirect."

set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
REQUESTS="${REQUESTS:-20}"
CONCURRENCY="${CONCURRENCY:-5}"
BURST_REQUESTS="${BURST_REQUESTS:-100}"
BURST_CONCURRENCY="${BURST_CONCURRENCY:-10}"

fail() {
    echo "ERROR: $1" >&2
    exit 1
}

for tool in ab curl python3; do
    command -v "$tool" >/dev/null 2>&1 || fail "required tool '$tool' not found on PATH"
done

echo "=================================================================="
echo "Redirect-path performance smoke test"
echo "This is a local engineering smoke test, not a production capacity benchmark."
echo "Target: $BASE_URL"
echo "=================================================================="
echo

curl -sf -o /dev/null "$BASE_URL/actuator/health" \
    || fail "app not reachable at $BASE_URL/actuator/health - is it running? (docker compose up -d && ./gradlew bootRun)"

echo "Obtaining a demo JWT for URL creation..."
TOKEN=$(curl -sf -X POST "$BASE_URL/api/v1/auth/token" \
    -H "Content-Type: application/json" \
    -d '{"subject":"perf-smoke-test","admin":false}' \
    | python3 -c "import json,sys; print(json.load(sys.stdin)['accessToken'])") \
    || fail "could not obtain a demo token from $BASE_URL/api/v1/auth/token"

create_short_code() {
    local suffix="$1"
    local url="https://example.com/perf-smoke-test-${suffix}"
    curl -sf -X POST "$BASE_URL/api/v1/urls" \
        -H "Content-Type: application/json" \
        -H "Authorization: Bearer $TOKEN" \
        -d "{\"url\":\"$url\"}" \
        | python3 -c "import json,sys; print(json.load(sys.stdin)['shortCode'])"
}

run_ab() {
    local label="$1" shortCode="$2" n="$3" c="$4"
    echo
    echo "------------------------------------------------------------------"
    echo "$label"
    echo "shortCode: $shortCode | requests=$n concurrency=$c | URL: $BASE_URL/$shortCode"
    echo "------------------------------------------------------------------"
    # -l: don't treat variable response-body length as a failure (a redirect's body
    # isn't guaranteed byte-identical across requests/connections).
    ab -n "$n" -c "$c" -l "$BASE_URL/$shortCode"
}

echo "Creating a short code for Scenario A and pre-warming its cache entry..."
CODE_A=$(create_short_code "a-$$") || fail "could not create short code for Scenario A"
curl -s -o /dev/null "$BASE_URL/$CODE_A" || fail "warm-up request for Scenario A failed"
run_ab "Scenario A - cache warm (redirect served from Redis)" "$CODE_A" "$REQUESTS" "$CONCURRENCY"

echo
echo "Waiting 65s for the anonymous rate-limit window to reset before Scenario B"
echo "(Scenario A + the warm-up request already consumed part of this minute's budget;"
echo "starting Scenario B in a fresh window keeps its numbers clean)..."
sleep 65

echo "Creating a fresh, never-requested short code for Scenario B..."
CODE_B=$(create_short_code "b-$$") || fail "could not create short code for Scenario B"
run_ab "Scenario B - cache cold start (first request requires Postgres; converges to warm)" "$CODE_B" "$REQUESTS" "$CONCURRENCY"

echo
echo "Waiting 65s for the anonymous rate-limit window to reset before Scenario C..."
sleep 65

echo "Creating a short code for Scenario C (deliberate rate-limit burst)..."
CODE_C=$(create_short_code "c-$$") || fail "could not create short code for Scenario C"
echo "This burst deliberately exceeds RATE_LIMIT_ANONYMOUS_PER_MINUTE (default 30/min)."
echo "Expect a mix of 302 (allowed) and 429 (rate-limited) responses below - that split"
echo "is the point of this scenario: confirming the limiter actually engages, not a defect."
run_ab "Scenario C - deliberate burst exceeding the anonymous rate limit" "$CODE_C" "$BURST_REQUESTS" "$BURST_CONCURRENCY"

echo
echo "=================================================================="
echo "Done. Results are printed above verbatim from ab - see"
echo "docs/performance-validation.md for how to interpret them."
echo "=================================================================="
