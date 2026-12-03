#!/usr/bin/env bash
# Deploy (install/upgrade) the Niord Helm release to the current kube context
# (expected to be OrbStack's "orbstack" context).
#
#   ./deploy.sh                 # helm upgrade --install, then wait for rollout
#   ./deploy.sh --no-wait       # don't block on rollout
#   ./deploy.sh --secom         # also create the SECOM test secrets + enable SECOM
#   ./deploy.sh --secom-client  # --secom + deploy the in-cluster SECOM test client and point
#                               # Niord's service-registry lookup at it (k8s/secom-test-client/)
#
# EXTRA_HELM_ARGS can append additional helm values, e.g. the renewal rehearsal's
#   EXTRA_HELM_ARGS="-f my-values.yaml --set secom.renewal.enabled=true" ./deploy.sh --secom
# (appended last, so its --set flags win over the pinned defaults below).
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
CHART_DIR="${REPO_ROOT}/k8s/helm/niord"
RELEASE="${RELEASE:-niord}"
NAMESPACE="${NAMESPACE:-niord}"

WAIT_ARGS=(--wait --timeout 10m)
# Always set the feature toggles explicitly: `helm upgrade` without value flags REUSES the
# previous release's user-supplied values, so a plain deploy after an enabling run would
# otherwise silently keep the feature on. EXTRA_HELM_ARGS (last) can override these pins.
SECOM_ARGS=(--set secom.enabled=false)
# The chart requires the deployment's mode (app.settings.mode). The local bundle runs in the
# development mode, as ./start-local.sh does: not production, so the web apps show their banner
# and the backend labels what it sends to the public as test data.
PIN_ARGS=(--set secom.renewal.enabled=false --set app.settings.mode=development)
SECOM_CLIENT=0
for arg in "$@"; do
  case "$arg" in
    --no-wait) WAIT_ARGS=() ;;
    --secom)   SECOM_ARGS=(--set secom.enabled=true) ;;
    # The test client doubles as the MCP service registry; the callback endpoint is the
    # in-cluster proxy, so the client's signed acknowledgements can reach us.
    # The client is plain http on a cluster-internal address (the test PKI cannot issue peer
    # server certificates), which Niord refuses to push to unless the test-only
    # secomAllowInsecureEndpoints setting is on.
    --secom-client)
      SECOM_CLIENT=1
      SECOM_ARGS=(--set secom.enabled=true
        --set secom.settings.secomServiceRegistryUrl=http://secom-test-client:8080
        --set "secom.settings.secomCallbackEndpoint=http://${RELEASE}-proxy:18888/api/secom"
        --set secom.settings.secomAllowInsecureEndpoints=true) ;;
    *) echo "unknown option: $arg" >&2; exit 2 ;;
  esac
done

# The chart's realm is the integration tests' realm, byte for byte: one realm whose domain clients
# carry the domain ids (niord-nw, niord-nm, ...), the only client a domain's roles are read from. A
# deploy never copies one file over the other, which would leave a changed tracked file behind and
# hide which of the two is stale: a difference stops it before anything reaches the cluster.
TEST_REALM="${REPO_ROOT}/niord/src/test/resources/keycloak/niord-realm.json"
CHART_REALM="${CHART_DIR}/files/niord-realm.json"
if ! cmp -s "${TEST_REALM}" "${CHART_REALM}"; then
  echo "ERROR: the chart's realm differs from the integration tests' realm:" >&2
  echo "         ${CHART_REALM}" >&2
  echo "         ${TEST_REALM}" >&2
  echo "       They are one realm. Decide which change is right, make the two files equal and commit both;" >&2
  echo "       this script does not copy one over the other (k8s/README.md, \"What gets deployed\")." >&2
  exit 1
fi

command -v helm >/dev/null || { echo "ERROR: helm not installed (brew install helm)" >&2; exit 1; }

CTX="$(kubectl config current-context 2>/dev/null || echo '?')"
echo ">> kube context: ${CTX}  (expected: orbstack)"

# The app builds the schema with Liquibase on startup; a new database holds no data until it is
# bootstrapped once with scripts/bootstrap.sh (k8s/README.md, Quick start).

if [[ "${SECOM_ARGS[*]}" == *"secom.enabled=true"* ]]; then
  echo ">> Creating the SECOM test secrets (committed test PKI)"
  NAMESPACE="${NAMESPACE}" "${REPO_ROOT}/k8s/scripts/secom-test-secrets.sh"
fi

echo ">> helm upgrade --install ${RELEASE} (namespace: ${NAMESPACE})"
# EXTRA_HELM_ARGS is deliberately word-split (no quotes): it is a flat flag string.
# shellcheck disable=SC2086
helm upgrade --install "${RELEASE}" "${CHART_DIR}" \
  --namespace "${NAMESPACE}" \
  --create-namespace \
  ${SECOM_ARGS[@]+"${SECOM_ARGS[@]}"} \
  ${PIN_ARGS[@]+"${PIN_ARGS[@]}"} \
  ${WAIT_ARGS[@]+"${WAIT_ARGS[@]}"} \
  ${EXTRA_HELM_ARGS:-}

if [[ "$SECOM_CLIENT" == "1" ]]; then
  echo ">> Deploying the SECOM test client"
  NAMESPACE="${NAMESPACE}" "${REPO_ROOT}/k8s/scripts/secom-test-client.sh"
fi

echo
echo ">> Pods:"
kubectl -n "${NAMESPACE}" get pods
