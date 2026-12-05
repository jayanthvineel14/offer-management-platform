#!/usr/bin/env bash
# Walks a decision run through the full loop against a running stack:
# two live offers -> request a run for tomorrow -> engine decides -> funnel and
# guardrails -> delivery approved by a second person -> sync-worker uploads the
# audiences to mock Marketing Cloud -> responses reported back into offer-service.
# Run it again to see the next run use those responses and compare audience sizes.
set -euo pipefail

API_URL="${API_URL:-http://localhost:8080/api/v1}"
SERVICE_URL="${SERVICE_URL:-http://localhost:8081}"
MC_URL="${MC_URL:-http://localhost:9090}"
MAKER="${MAKER:-alice.analyst}"
CHECKER="${CHECKER:-bob.approver}"
TIMEOUT_SECONDS="${TIMEOUT_SECONDS:-300}"

for tool in curl jq; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "This script needs $tool on the PATH." >&2
    exit 1
  fi
done

# offer-service checks send dates and offer windows against UTC.
send_date=$(jq -rn 'now + 86400 | strftime("%Y-%m-%d")')
end_date=$(jq -rn 'now + 31 * 86400 | strftime("%Y-%m-%d")')

body_file=$(mktemp)
trap 'rm -f "$body_file"' EXIT

# call METHOD URL USER [extra curl args...]; prints the HTTP status, body goes to $body_file.
call() {
  local method=$1 url=$2 user=$3
  shift 3
  curl --silent --show-error --output "$body_file" --write-out '%{http_code}' \
    --request "$method" \
    --header "X-User: $user" \
    --header "X-Request-Id: demo-$(date +%s)-$RANDOM" \
    "$@" \
    "$url"
}

expect_status() {
  local expected=$1 actual=$2 step=$3
  if [[ "$actual" != "$expected" ]]; then
    echo "$step failed: expected HTTP $expected, got $actual" >&2
    jq . "$body_file" >&2 2>/dev/null || cat "$body_file" >&2
    exit 1
  fi
}

# wait_offer_live ID: polls until the offer leaves PUBLISHING; fails unless it is LIVE.
wait_offer_live() {
  local id=$1 status=PUBLISHING deadline=$(($(date +%s) + TIMEOUT_SECONDS))
  while [[ "$status" == "PUBLISHING" ]]; do
    if (($(date +%s) > deadline)); then
      echo "   offer $id still PUBLISHING after ${TIMEOUT_SECONDS}s; is sync-worker running?" >&2
      exit 1
    fi
    sleep 1
    expect_status 200 "$(call GET "$API_URL/offers/$id" "$MAKER")" "Offer status"
    status=$(jq -r .status "$body_file")
  done
  if [[ "$status" != "LIVE" ]]; then
    echo "   offer $id ended $status" >&2
    exit 1
  fi
}

# ensure_offer PRODUCT JSON: prints the id of a live offer for PRODUCT that is active
# on the send date, creating, approving and publishing one from JSON if there is none.
ensure_offer() {
  local product=$1 json=$2 id version
  expect_status 200 "$(call GET "$API_URL/offers" "$MAKER")" "List offers"
  id=$(jq -r --arg p "$product" --arg d "$send_date" \
    '[.[] | select(.productCode == $p and .status == "LIVE" and .startDate <= $d and .endDate >= $d)][0].id // empty' \
    "$body_file")
  if [[ -n "$id" ]]; then
    echo "   reusing live $product offer $id" >&2
    echo "$id"
    return
  fi
  expect_status 201 "$(call POST "$API_URL/offers" "$MAKER" --header 'Content-Type: application/json' --data "$json")" \
    "Create $product offer"
  id=$(jq -r .id "$body_file")
  version=$(jq -r .version "$body_file")
  expect_status 200 "$(call POST "$API_URL/offers/$id/submit" "$MAKER")" "Submit $product offer"
  expect_status 200 "$(call POST "$API_URL/offers/$id/approve" "$CHECKER")" "Approve $product offer"
  expect_status 202 "$(call POST "$API_URL/offers/$id/publish" "$MAKER" --header "If-Match: \"$version\"")" \
    "Publish $product offer"
  wait_offer_live "$id"
  echo "   created and published $product offer $id" >&2
  echo "$id"
}

# wait_run ID STATUS...: polls the run until its status is not one of the given ones.
wait_run() {
  local id=$1 status
  shift
  local deadline=$(($(date +%s) + TIMEOUT_SECONDS))
  while true; do
    expect_status 200 "$(call GET "$API_URL/decision-runs/$id" "$MAKER")" "Run status"
    status=$(jq -r .status "$body_file")
    local waiting=false s
    for s in "$@"; do
      [[ "$status" == "$s" ]] && waiting=true
    done
    $waiting || break
    if (($(date +%s) > deadline)); then
      echo "   run $id still $status after ${TIMEOUT_SECONDS}s" >&2
      exit 1
    fi
    sleep 2
  done
}

travel_json=$(jq -n --arg start "$send_date" --arg end "$end_date" '{
  name: "Travel Card, run demo \($start)",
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
    {type: "CREDIT_SCORE_BAND", values: ["GOOD", "VERY_GOOD", "EXCELLENT"]}
  ],
  audience: {segmentCode: "ALL", channels: ["EMAIL", "SMS"], controlGroupPercent: 5,
             priority: 80, valueScore: 145, audienceCap: 100000}
}')

savings_json=$(jq -n --arg start "$send_date" --arg end "$end_date" '{
  name: "Savings Boost, run demo \($start)",
  productCode: "HISA",
  startDate: $start,
  endDate: $end,
  budgetCap: 150000,
  terms: {promoRate: 4.25, promoDays: 120, newMoneyMinimum: 5000},
  disclaimer: "Promotional rate applies to new money for 120 days. Eligible deposits are protected by CDIC up to applicable limits.",
  messages: {
    EMAIL: {subject: "4.25% on new savings for 120 days", body: "Grow your savings faster. Unsubscribe: %%unsub_center_url%%"},
    PUSH: {subject: "Savings at 4.25%", body: "Earn 4.25% on new money for 120 days. Tap to open a savings account."}
  },
  eligibility: [{type: "MIN_AGE", values: ["18"]}],
  audience: {segmentCode: "ALL", channels: ["EMAIL", "PUSH"], controlGroupPercent: 10,
             priority: 60, valueScore: 90, audienceCap: 40000}
}')

echo "1. Making sure two offers are live on $send_date"
travel_id=$(ensure_offer CC-TRAVEL "$travel_json")
savings_id=$(ensure_offer HISA "$savings_json")

echo "2. $MAKER requests a decision run for $send_date"
request=$(jq -n --arg a "$travel_id" --arg b "$savings_id" --arg d "$send_date" '{offerIds: [$a, $b], sendDate: $d}')
expect_status 201 "$(call POST "$API_URL/decision-runs" "$MAKER" --header 'Content-Type: application/json' --data "$request")" \
  "Request run"
run_id=$(jq -r .id "$body_file")
echo "   run $run_id, manifest $(jq -r .manifestSha256 "$body_file" | cut -c1-12)..."

echo "3. Waiting for decision-engine to claim and decide it"
wait_run "$run_id" REQUESTED RUNNING
status=$(jq -r .status "$body_file")
echo "   run is $status"
jq -r '.summary // empty | "   snapshot as of \(.snapshot.asOf): \(.snapshot.rows) customers, \(.totals.contacts) contacts planned"' "$body_file"
jq -r '.offers as $offers | .summary.offers[]? |
  . as $f | ($offers[] | select(.offerId == $f.offerId) | .name) as $name |
  "   \($name): \($f.evaluated) evaluated -> " +
  ([$f.stages[] | "\(.stage | ascii_downcase) -\(.dropped)"] | join(", ")) +
  " -> audience \($f.audience), control \($f.controlGroup)"' "$body_file"
jq -r '.guardrails[] | select(.outcome != "PASS") | "   guardrail \(.code): \(.outcome) \(.detail)"' "$body_file"
if [[ "$status" != "AWAITING_APPROVAL" ]]; then
  echo "   failure: $(jq -r '.failureReason // "none"' "$body_file")" >&2
  exit 1
fi

if [[ "$(jq -r .driftBreached "$body_file")" == "true" ]]; then
  echo "4. Audience drift is above the threshold, so $MAKER cannot release the run"
  expect_status 403 "$(call POST "$API_URL/decision-runs/$run_id/approve-delivery" "$MAKER")" "Self-approval"
  echo "   refused with 403: $(jq -r .detail "$body_file")"
else
  echo "4. No drift beyond the threshold; a second person approves anyway"
fi
expect_status 200 "$(call POST "$API_URL/decision-runs/$run_id/approve-delivery" "$CHECKER")" "Approve delivery"
echo "   $CHECKER approved delivery; run is $(jq -r .status "$body_file")"

echo "5. Waiting for sync-worker to upload and reconcile every audience"
wait_run "$run_id" DELIVERING
jq -r '.offers as $offers | .audiences[] | . as $a |
  ($offers[] | select(.offerId == $a.offerId) | .name) as $name |
  "   \($name) \(.channel): \(.rowCount) decided, \(.acceptedRows // 0) accepted of \(.expectedRows // 0) expected, \(.status)"' \
  "$body_file"
status=$(jq -r .status "$body_file")
if [[ "$status" != "DELIVERED" ]]; then
  echo "   run ended $status: $(jq -r '.failureReason // "no reason recorded"' "$body_file")" >&2
  exit 1
fi

echo "6. Reporting responses for the travel card email audience back to offer-service"
curl --silent --fail --show-error --output "$body_file" \
  "$MC_URL/admin/audience?runId=$run_id&offerId=$travel_id&channel=EMAIL&limit=20"
keys=()
while IFS= read -r key; do
  keys+=("$key")
done < <(jq -r '.customerKeys[]' "$body_file")
if ((${#keys[@]} == 0)); then
  echo "   the email audience is empty; nothing to report"
  exit 0
fi
occurred=$(jq -rn 'now | strftime("%Y-%m-%dT%H:%M:%SZ")')
# Everyone was sent the email; half opened, a quarter clicked, the first applied
# and the last two unsubscribed.
events=$(printf '%s\n' "${keys[@]}" | jq -R . | jq -s --arg run "$run_id" --arg offer "$travel_id" --arg at "$occurred" '
  length as $n |
  [to_entries[] | .key as $i | .value as $key |
    ({type: "SENT"},
     (select($i < $n / 2) | {type: "OPENED"}),
     (select($i < $n / 4) | {type: "CLICKED"}),
     (select($i == 0) | {type: "APPLIED"}),
     (select($n > 2 and $i >= $n - 2) | {type: "UNSUBSCRIBED"}))
    | . + {eventId: "demo-\($run)-\($i)-\(.type)", customerKey: $key, channel: "EMAIL",
           occurredAt: $at, offerId: $offer, runId: $run}]')
status=$(call POST "$SERVICE_URL/internal/responses" "$MAKER" --header 'Content-Type: application/json' \
  --data "$(jq -n --argjson e "$events" '{events: $e}')")
expect_status 200 "$status" "Report responses"
echo "   accepted $(jq .accepted "$body_file"), duplicates $(jq .duplicates "$body_file")"
echo "   ${#keys[@]} sends now count toward the contact-frequency checks. Customer ${keys[0]} applied,"
echo "   so the next run treats them as holding the card; unsubscribers are not emailed again."

echo
echo "Open http://localhost:8080/runs/$run_id to see the funnel and delivery in the web app."
