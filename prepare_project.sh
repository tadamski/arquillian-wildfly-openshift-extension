PROJECT_DIR=$(pwd)

eval "$(crc oc-env)"

echo "creating project wildfly-testsuite"
oc login -u developer -p developer https://api.crc.testing:6443 > /dev/null
oc new-project wildfly-testsuite > /dev/null

echo "installing wildfly-operator"
oc login -u kubeadmin -p kubeadmin https://api.crc.testing:6443 > /dev/null
if [[ -z "$OPERATOR_DIR" ]]; then
    echo "Must provide the directory of wildfly-operator in OPERATOR_DIR variable" 1>&2
    exit 1
fi
cd "$OPERATOR_DIR" || exit

echo "installing operator CRDs"
make install >> /dev/null

# The operator must run the code from OPERATOR_DIR's checked-out branch (e.g. the WFLY-22192
# strict-routing proxy), NOT quay.io/wildfly/wildfly-operator:latest. `make deploy` only applies
# manifests, so we build the image here and push it to CRC's cluster-internal registry, then deploy
# pointing the controller at that image.
echo "exposing internal image registry"
oc patch configs.imageregistry.operator.openshift.io/cluster --type merge \
    -p '{"spec":{"defaultRoute":true}}' > /dev/null 2>&1 || true
REGISTRY_HOST=""
for _ in $(seq 1 30); do
    REGISTRY_HOST=$(oc get route default-route -n openshift-image-registry \
        -o jsonpath='{.spec.host}' 2>/dev/null)
    [[ -n "$REGISTRY_HOST" ]] && break
    sleep 2
done
if [[ -z "$REGISTRY_HOST" ]]; then
    echo "Could not determine internal registry route host" 1>&2
    exit 1
fi

# Push via the external registry route; the operator pulls via the in-cluster registry service.
OPERATOR_IMG_PUSH="$REGISTRY_HOST/wildfly-testsuite/wildfly-operator:dev"
OPERATOR_IMG_PULL="image-registry.openshift-image-registry.svc:5000/wildfly-testsuite/wildfly-operator:dev"
GO_LDFLAGS_ARG="-X 'github.com/wildfly/wildfly-operator/version.Version=$(git describe --tags --always --dirty)'"

echo "building operator image from branch $(git rev-parse --abbrev-ref HEAD)"
podman build -t "$OPERATOR_IMG_PUSH" --build-arg GO_LDFLAGS="$GO_LDFLAGS_ARG" .

echo "pushing operator image to internal registry"
podman login -u kubeadmin -p "$(oc whoami -t)" "$REGISTRY_HOST" --tls-verify=false > /dev/null
podman push --tls-verify=false "$OPERATOR_IMG_PUSH"

echo "deploying operator ($OPERATOR_IMG_PULL)"
oc project wildfly-testsuite > /dev/null
make deploy IMG="$OPERATOR_IMG_PULL" >> /dev/null
oc adm policy add-role-to-user wildfly-operator developer --role-namespace=wildfly-testsuite -n wildfly-testsuite
echo "logging as developer"
oc login -u developer -p developer https://api.crc.testing:6443 > /dev/null
cd "$PROJECT_DIR" || exit

echo "adding haproxy helm chart"
helm repo add haproxytech https://haproxytech.github.io/helm-charts > /dev/null
helm repo update > /dev/null

echo "creating postgresql database"
cd "$PROJECT_DIR"/postgres
oc new-build --name build-postgres --binary --strategy docker > /dev/null
oc start-build build-postgres --from-dir=. > /dev/null
oc apply -f ./postgres.yaml > /dev/null
oc expose svc/postgres > /dev/null
cd "$PROJECT_DIR" || exit