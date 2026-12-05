#!/usr/bin/env bash
# Walks one offer through the full flow against a running stack:
# create (maker) -> submit -> self-approval refused (403) -> approve (checker)
# -> publish with If-Match -> wait for the relay to report LIVE or SYNC_FAILED.
set -euo pipefail

API_URL="${API_URL:-http://localhost:8080/api/v1}"
MC_URL="${MC_URL:-http://localhost:9090}"
MAKER="${MAKER:-alice.analyst}"
CHECKER="${CHECKER:-bob.approver}"
TIMEOUT_SECONDS="${TIMEOUT_SECONDS:-90}"

for tool in curl jq; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "This script needs $tool on the PATH." >&2
    exit 1
  fi
done

# Each run uses a random future window so repeated runs do not trip the
# overlapping-offer rule for the same product.
offset_days=$(( (RANDOM * 32768 + RANDOM) % 20000 + 400 ))
start_date=$(jq -rn --argjson d "$offset_days" 'now + $d * 86400 | strftime("%Y-%m-%d")')
end_date=$(jq -rn --argjson d "$offset_days" 'now + ($d + 30) * 86400 | strftime("%Y-%m-%d")')

body_file=$(mktemp)
trap 'rm -f "$body_file"' EXIT

# call METHOD PATH USER [extra curl args...]; prints the HTTP status, body goes to $body_file.
call() {
  local method=$1 path=$2 user=$3
  shift 3
  curl --silent --show-error --output "$body_file" --write-out '%{http_code}' \
    --request "$method" \
    --header "X-User: $user" \
    --header "X-Request-Id: demo-$(date +%s)-$RANDOM" \
    "$@" \
    "$API_URL$path"
}

expect_status() {
  local expected=$1 actual=$2 step=$3
  if [[ "$actual" != "$expected" ]]; then
    echo "$step failed: expected HTTP $expected, got $actual" >&2
    jq . "$body_file" >&2 2>/dev/null || cat "$body_file" >&2
    exit 1
  fi
}

offer_json=$(jq -n --arg start "$start_date" --arg end "$end_date" '{
  name: "Demo Travel Card \($start)",
  productCode: "CC-TRAVEL",
  startDate: $start,
  endDate: $end,
  budgetCap: 250000,
  terms: {annualFeeWaiverMonths: 12, welcomeBonusPoints: 40000, creditLimitMin: 5000, creditLimitMax: 25000},
  disclaimer: "First-year annual fee waived on new accounts. The standard purchase APR applies. Conditions apply.",
  messages: {
    EMAIL: {subject: "Your first year with no annual fee", body: "Earn 40,000 welcome points. Unsubscribe: %%unsub_center_url%%"},
    SMS: {body: "Travel card: first year free and 40,000 points. Reply STOP to opt out."}
  },
  eligibility: [
    {type: "MIN_AGE", values: ["18"]},
    {type: "PROVINCE", values: ["ON", "QC"]},
    {type: "CREDIT_SCORE_BAND", values: ["GOOD", "VERY_GOOD", "EXCELLENT"]}
  ],
  audience: {segmentCode: "ALL", channels: ["EMAIL", "SMS"], controlGroupPercent: 5,
             priority: 80, valueScore: 145, audienceCap: 100000}
}')

echo "1. $MAKER creates a draft ($start_date to $end_date)"
status=$(call POST /offers "$MAKER" --header 'Content-Type: application/json' --data "$offer_json")
expect_status 201 "$status" "Create"
offer_id=$(jq -r .id "$body_file")
version=$(jq -r .version "$body_file")
echo "   offer $offer_id, version $version, hash $(jq -r .contentHash "$body_file" | cut -c1-12)..."

echo "2. $MAKER submits it for approval"
status=$(call POST "/offers/$offer_id/submit" "$MAKER")
expect_status 200 "$status" "Submit"

echo "3. $MAKER tries to approve their own change"
status=$(call POST "/offers/$offer_id/approve" "$MAKER")
expect_status 403 "$status" "Self-approval"
echo "   refused with 403: $(jq -r .detail "$body_file")"

echo "4. $CHECKER approves version $version"
status=$(call POST "/offers/$offer_id/approve" "$CHECKER")
expect_status 200 "$status" "Approve"

echo "5. Publishing without If-Match is refused"
status=$(call POST "/offers/$offer_id/publish" "$MAKER")
expect_status 412 "$status" "Publish without If-Match"

echo "6. $MAKER publishes with If-Match: \"$version\""
status=$(call POST "/offers/$offer_id/publish" "$MAKER" --header "If-Match: \"$version\"")
expect_status 202 "$status" "Publish"
echo "   queued outbox event $(jq -r .eventId "$body_file") (key $(jq -r .idempotencyKey "$body_file"))"

echo "7. Waiting for the relay to deliver to Marketing Cloud"
deadline=$(( $(date +%s) + TIMEOUT_SECONDS ))
offer_status=PUBLISHING
while [[ "$offer_status" == "PUBLISHING" ]]; do
  if (( $(date +%s) > deadline )); then
    echo "   still PUBLISHING after ${TIMEOUT_SECONDS}s; is sync-worker running?" >&2
    exit 1
  fi
  sleep 1
  status=$(call GET "/offers/$offer_id" "$MAKER")
  expect_status 200 "$status" "Status check"
  offer_status=$(jq -r .status "$body_file")
done
echo "   offer is $offer_status"

if curl --silent --fail "$MC_URL/admin/state" --output "$body_file"; then
  echo "   mock Marketing Cloud: $(jq '.rows | length' "$body_file") data extension row(s), $(jq '.journeyEntries | length' "$body_file") journey entry event(s), $(jq .failedRequests "$body_file") injected failure(s)"
fi

[[ "$offer_status" == "LIVE" ]]
