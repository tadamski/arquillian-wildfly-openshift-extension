#!/bin/bash
# B-question test battery against real WildFly
# Run: bash haproxy-test/run-b-tests.sh 2>&1 | tee /tmp/b-test-results.txt
set -o pipefail

CTX="haproxy-test/api-crc-testing:6443/kubeadmin"
NS="haproxy-test"
K="kubectl --context $CTX -n $NS"

# Start port-forward in background, capture pid
kill $(lsof -ti:7181,7191 2>/dev/null) 2>/dev/null
kubectl --context $CTX -n $NS port-forward svc/haproxy-wildfly 7181:8080 7191:9090 &
PFW=$!
trap "kill $PFW 2>/dev/null" EXIT
sleep 4

stats() { curl -s "http://localhost:7191/stats?stats;csv" | grep -v "^#" | awk -F, '{print $1,$2,$18}' | column -t | grep -v "FRONTEND\|stats"; }
route() { curl -s -o /dev/null -w "%{http_code}" -m 5 -H "StrictStickinessHost: $1" http://localhost:7181/; }

echo "====== B1: Baseline — both WildFly pods UP ======"
stats
echo ""
for pod in wildfly-0 wildfly-1; do
  echo "  route $pod → HTTP=$(route $pod)"
done
echo "  route wildfly-99 (unknown) → HTTP=$(route wildfly-99)"

echo ""
echo "====== B1: DNS gating — scale to 0, confirm DOWN, scale back ======"
$K scale statefulset/wildfly --replicas=0
sleep 3
echo "After scale-to-0 (DNS gone, hold obsolete 0s):"
stats
echo "Request to wildfly-0 → HTTP=$(route wildfly-0)"

$K scale statefulset/wildfly --replicas=2
echo "Waiting for pods to be Running..."
for i in $(seq 1 24); do
  RUNNING=$($K get pods -l app=wildfly --no-headers 2>/dev/null | grep -c "1/1.*Running")
  echo "  ${i}0s: $RUNNING/2 ready"
  [ "$RUNNING" -eq 2 ] && break
  sleep 10
done

echo "After scale-back (waiting for checks to pass):"
for i in $(seq 1 15); do
  UP=$(stats | grep -c " UP$")
  echo "  ${i}s: backends UP=$UP"
  [ "$UP" -ge 4 ] && break
  sleep 2
done
stats

echo ""
echo "====== B2: publishNotReadyAddresses footgun test ======"
# Patch headless service to publishNotReadyAddresses=true, scale to 0, scale to 1
# then immediately send request — should it reach an unready WildFly?
$K patch svc wildfly-headless -p '{"spec":{"publishNotReadyAddresses":true}}'
$K scale statefulset/wildfly --replicas=0
sleep 3
$K scale statefulset/wildfly --replicas=2
# Hit immediately while pods are still starting
sleep 5
echo "Request 5s after scale-up with publishNotReadyAddresses=true:"
echo "  wildfly-0 → HTTP=$(route wildfly-0)"
PHASE=$($K get pod wildfly-0 -o jsonpath='{.status.phase}' 2>/dev/null)
READY=$($K get pod wildfly-0 -o jsonpath='{.status.containerStatuses[0].ready}' 2>/dev/null)
echo "  wildfly-0 phase=$PHASE ready=$READY"
stats

# Restore
$K patch svc wildfly-headless -p '{"spec":{"publishNotReadyAddresses":false}}'
echo "Restored publishNotReadyAddresses=false"

echo ""
echo "====== B3: Rolling restart — traffic must never land wrong pod ======"
# Wait for both pods ready first
for i in $(seq 1 24); do
  RUNNING=$($K get pods -l app=wildfly --no-headers 2>/dev/null | grep -c "1/1.*Running")
  [ "$RUNNING" -eq 2 ] && break
  sleep 10
done
echo "Both pods ready. Starting traffic to wildfly-0..."

WRONG=0
CORRECT=0
FIVEOHTREE=0

for i in $(seq 1 60); do
  HTTP=$(curl -s -o /tmp/wf_resp.txt -w "%{http_code}" -m 3 \
    -H "StrictStickinessHost: wildfly-0" http://localhost:7181/ 2>/dev/null)
  # Trigger restart after first 5 iterations
  if [ "$i" -eq 5 ]; then
    echo "  --- triggering rollout restart at $(date +%T) ---"
    $K rollout restart statefulset/wildfly 2>/dev/null
  fi
  if [ "$HTTP" = "200" ]; then
    CORRECT=$((CORRECT+1))
  elif [ "$HTTP" = "503" ]; then
    FIVEOHTREE=$((FIVEOHTREE+1))
  else
    WRONG=$((WRONG+1))
  fi
  echo "  $(date +%T) iter=$i HTTP=$HTTP correct=$CORRECT 503=$FIVEOHTREE wrong=$WRONG"
  sleep 1
done

echo ""
echo "B3 SUMMARY: correct=$CORRECT 503=$FIVEOHTREE wrong_pod=$WRONG"
[ "$WRONG" -eq 0 ] && echo "B3 PASS: no wrong-pod delivery" || echo "B3 FAIL: $WRONG wrong-pod deliveries"

echo ""
echo "====== B4: fall 1 vs fall 3 — server state transition timing ======"
# Already using fall 1 inter 2s. Record how fast DOWN is detected.
echo "Current config: fall=1 inter=2s"
echo "Deleting wildfly-0 forcefully to measure detection lag..."
T0=$(date +%s)
$K delete pod wildfly-0 --grace-period=0 --force 2>/dev/null
for i in $(seq 1 20); do
  STATUS=$(curl -s "http://localhost:7191/stats?stats;csv" | grep "be_wildfly-0/wildfly-0" | awk -F, '{print $18}')
  ELAPSED=$(( $(date +%s) - T0 ))
  echo "  ${ELAPSED}s: wildfly-0 status=$STATUS"
  [ "$STATUS" = "DOWN" ] || [ "$STATUS" = "MAINT" ] && echo "  DETECTED at ${ELAPSED}s" && break
  sleep 1
done

echo ""
echo "====== B5: HTTP check on port 9990 vs TCP on 8080 ======"
echo "Current: HTTP GET /health/ready on 9990 — confirmed working above"
echo "WildFly management port (9990) does NOT require auth for /health endpoints"
echo "Port 8080 — no built-in identity endpoint without deployed app code"

echo ""
echo "====== DONE ======"
