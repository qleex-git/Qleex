#!/usr/bin/env bash
# provision-postbox.sh — bridges the Terraform-unsupported parts of Postbox
# provisioning. Yandex Cloud Postbox is SES v2 compatible; identity and
# configuration sets are created via `aws sesv2` against the Postbox endpoint
# (postbox.cloud.yandex.net).
#
# Run AFTER `tofu apply` in the target environment; pulls the YDS coordinates
# + bridge SA ID from the Terraform outputs and wires the configuration set's
# event-destination subscription to the stream.
#
# Usage:
#   provision-postbox.sh <env> <sender-domain>
#
# Example:
#   provision-postbox.sh prod qleex.com
#
# Pre-requisites:
#   - aws-cli ≥ 2.x on PATH; configured with a profile named `qleex-postbox`
#     pointing at static keys for an SA with `postbox.editor` role.
#   - jq on PATH.
#   - tofu on PATH; CWD is the repo root.
#   - YC bridge SA + YDS stream already provisioned (via Terraform module).

set -euo pipefail

ENV="${1:-}"
DOMAIN="${2:-}"
if [[ -z "$ENV" || -z "$DOMAIN" ]]; then
    echo "Usage: $0 <env> <sender-domain>" >&2
    echo "Example: $0 prod qleex.com" >&2
    exit 2
fi

PROFILE="${POSTBOX_AWS_PROFILE:-qleex-postbox}"
ENDPOINT="https://postbox.cloud.yandex.net"
TFDIR="infra/terraform/environments/${ENV}"

if [[ ! -d "$TFDIR" ]]; then
    echo "Terraform env dir not found: $TFDIR" >&2
    exit 2
fi

# Capture repo root BEFORE we pushd anywhere — otherwise the .secrets/ writes
# below land under the Terraform env dir, not the repo root where the operator
# expects them.
REPO_ROOT=$(pwd -P)

# Pull Terraform outputs (not the Lockbox-resident sensitive ones — the
# coordinates the operator already approved as visible).
pushd "$TFDIR" >/dev/null
# NOTE: `postbox_yds_stream` and `postbox_configuration_sets` are OBJECT outputs —
# `tofu output -raw` only supports string/number/bool and errors on objects, so use
# `-json` and pipe through jq. `postbox_bridge_service_account_id` is a string (-raw ok).
YDS_DB_PATH=$(tofu output -json 'postbox_yds_stream' 2>/dev/null | jq -r '.database_path' 2>/dev/null || true)
YDS_STREAM=$(tofu output -json 'postbox_yds_stream' 2>/dev/null | jq -r '.stream_name' 2>/dev/null || true)
CONFIG_TRACKED=$(tofu output -json 'postbox_configuration_sets' 2>/dev/null | jq -r '.tracked' 2>/dev/null || true)
CONFIG_UNTRACKED=$(tofu output -json 'postbox_configuration_sets' 2>/dev/null | jq -r '.untracked' 2>/dev/null || true)
BRIDGE_SA_ID=$(tofu output -raw 'postbox_bridge_service_account_id' 2>/dev/null || true)
popd >/dev/null

if [[ -z "$YDS_DB_PATH" || -z "$YDS_STREAM" || -z "$CONFIG_TRACKED" || -z "$CONFIG_UNTRACKED" || -z "$BRIDGE_SA_ID" ]]; then
    echo "Could not read Terraform outputs from $TFDIR." >&2
    echo "Run 'tofu apply' there first." >&2
    exit 1
fi

# Yandex Cloud Postbox accepts the AWS SES v2 KinesisFirehoseDestination shape, but the
# DeliveryStreamArn format encodes the YDB endpoint + topic name in a non-standard way.
# Per yandex.cloud/en/docs/postbox/operations/create-configuration the ARN looks like:
#
#   arn:aws:kinesis:::https://yds.serverless.yandexcloud.net/<region>/<folder>/<db-id>:<topic>
#
# but the docs example has a `keenesis` typo so verify the actual shape against the
# `aws sesv2 create-configuration-set-event-destination` error if this fails. The IamRoleArn
# slot is not a true AWS ARN — Yandex Postbox uses it as the SA ID with an `arn:yc:iam::`
# prefix.
YDS_KINESIS_ENDPOINT="https://yds.serverless.yandexcloud.net${YDS_DB_PATH}"
KINESIS_ARN="arn:aws:kinesis:::${YDS_KINESIS_ENDPOINT}:${YDS_STREAM}"
BRIDGE_SA_ARN="arn:yc:iam::serviceAccount/${BRIDGE_SA_ID}"

echo "Provisioning Postbox for ${DOMAIN} in ${ENV} environment..."
echo "  YDS stream: ${YDS_STREAM} (db=${YDS_DB_PATH})"
echo "  config sets: ${CONFIG_TRACKED}, ${CONFIG_UNTRACKED}"
echo

aws() {
    command aws --endpoint-url="$ENDPOINT" --profile "$PROFILE" "$@"
}

aws_safe_create() {
    local description="$1"; shift
    local already_exists_pattern="$1"; shift
    local output
    if output=$("$@" 2>&1); then
        echo "  $description ✓"
        printf '%s\n' "$output"
    else
        if echo "$output" | grep -qE "$already_exists_pattern"; then
            echo "  $description (already exists, skipped)"
        else
            echo "  $description ✗"
            printf '%s\n' "$output" >&2
            return 1
        fi
    fi
}

# 1. Sender identity — Yandex Cloud Postbox uses BYODKIM (Bring Your Own DKIM),
#    NOT AWS Easy DKIM. You generate the RSA keypair, hand Postbox the PRIVATE key
#    (it signs outbound mail), and publish ONE TXT record with the PUBLIC key at
#    `<selector>._domainkey.<domain>`. The `create-email-identity` call REQUIRES the
#    `--dkim-signing-attributes` (selector + private key) or it 400s with
#    "missing DKIM selector or/and DKIM private key".
DKIM_SELECTOR="${DKIM_SELECTOR:-pb2}"
mkdir -p "${REPO_ROOT}/.secrets/${ENV}"
IDENTITY_FILE="${REPO_ROOT}/.secrets/${ENV}/postbox-identity.json"
PRIV_PEM="${REPO_ROOT}/.secrets/${ENV}/dkim-${DKIM_SELECTOR}-private.pem"
PUB_PEM="${REPO_ROOT}/.secrets/${ENV}/dkim-${DKIM_SELECTOR}-public.pem"
ATTRS_JSON="${REPO_ROOT}/.secrets/${ENV}/dkim-${DKIM_SELECTOR}-attrs.json"

echo "Step 1/4: register email identity ${DOMAIN} (BYODKIM selector=${DKIM_SELECTOR})"
EXISTING=$(aws sesv2 get-email-identity --email-identity "$DOMAIN" 2>/dev/null | jq -r '.DkimAttributes.Status // empty' || true)
if [[ "$EXISTING" == "SUCCESS" ]]; then
    echo "  identity already verified (DKIM SUCCESS) — skipping create (idempotent)"
else
    if [[ ! -f "$PRIV_PEM" ]]; then
        openssl genrsa -out "$PRIV_PEM" 2048 2>/dev/null
        openssl rsa -in "$PRIV_PEM" -pubout -out "$PUB_PEM" 2>/dev/null
        chmod 600 "$PRIV_PEM"
    fi
    PRIV=$(grep -v 'BEGIN\|END' "$PRIV_PEM" | tr -d '\n')
    jq -n --arg sel "$DKIM_SELECTOR" --arg pk "$PRIV" \
        '{DomainSigningSelector:$sel, DomainSigningPrivateKey:$pk}' > "$ATTRS_JSON"
    chmod 600 "$ATTRS_JSON"
    # GOTCHA: publish the DKIM TXT (publish-dns-cloudflare.sh) and let it propagate
    # to public DNS BEFORE Postbox first checks it. Postbox caches a NEGATIVE DNS
    # result for the SOA minimum TTL (1800s on qleex.com), so if you create the
    # identity before the TXT is live, DKIM pins at FAILED for ~30 min. Recovery:
    # publish the TXT, then re-run with a FRESH selector (DKIM_SELECTOR=pb<N+1>).
    aws_safe_create "create-email-identity ${DOMAIN}" "AlreadyExists|already exists" \
        aws sesv2 create-email-identity --email-identity "$DOMAIN" \
            --dkim-signing-attributes "file://${ATTRS_JSON}"
fi

# Capture identity status + the exact DKIM TXT record to publish (BYODKIM — one TXT,
# public key only; the private key stays in $PRIV_PEM, mode 0600, never in this file).
PUB=$(grep -v 'BEGIN\|END' "$PUB_PEM" 2>/dev/null | tr -d '\n')
aws sesv2 get-email-identity --email-identity "$DOMAIN" 2>/dev/null \
    | jq --arg name "${DKIM_SELECTOR}._domainkey.${DOMAIN}" \
         --arg value "v=DKIM1;h=sha256;k=rsa;p=${PUB}" '{
        IdentityType,
        VerifiedForSendingStatus,
        DkimAttributes: { Status: .DkimAttributes.Status, Tokens: .DkimAttributes.Tokens },
        DkimTxtRecord: { name: $name, type: "TXT", value: $value }
    }' > "${IDENTITY_FILE}" || true
chmod 600 "${IDENTITY_FILE}" || true
echo "  DKIM TXT written to ${IDENTITY_FILE} (mode 0600) — publish via publish-dns-cloudflare.sh, then check-email-dns.sh"

# 2. Two configuration sets
for setname in "$CONFIG_TRACKED" "$CONFIG_UNTRACKED"; do
    echo
    echo "Step 2/4: create configuration set ${setname}"
    aws_safe_create "create-configuration-set ${setname}" "AlreadyExists|already exists" \
        aws sesv2 create-configuration-set --configuration-set-name "$setname"
done

# 3. Engagement-tracking flags. Tracked = open + click on; Untracked = both off.
echo
echo "Step 3/4: configure tracking options"
aws sesv2 put-configuration-set-tracking-options \
    --configuration-set-name "$CONFIG_TRACKED" \
    --custom-redirect-domain "track.${DOMAIN}" >/dev/null 2>&1 || \
    echo "  Warning: tracked-set tracking options refused — verify Postbox quota."
# UNTRACKED needs no tracking-options put — defaults are off; if Postbox added
# them later, an explicit `put-configuration-set-tracking-options` with empty
# domain would clear the redirect, but that's not currently supported by the
# SES v2 API surface.

# 4. Event destination wiring — both sets emit to the YDS stream
for setname in "$CONFIG_TRACKED" "$CONFIG_UNTRACKED"; do
    echo
    echo "Step 4/4: wire event destination for ${setname}"
    # Event types: TRACKED gets the full set; UNTRACKED is BOUNCE/COMPLAINT/DELIVERY only.
    if [[ "$setname" == "$CONFIG_TRACKED" ]]; then
        EVENT_TYPES='["BOUNCE","COMPLAINT","DELIVERY","OPEN","CLICK","SUBSCRIPTION"]'
    else
        EVENT_TYPES='["BOUNCE","COMPLAINT","DELIVERY"]'
    fi
    DEST_PAYLOAD=$(cat <<EOF
{
  "Enabled": true,
  "MatchingEventTypes": $EVENT_TYPES,
  "KinesisFirehoseDestination": {
    "DeliveryStreamArn": "$KINESIS_ARN",
    "IamRoleArn": "$BRIDGE_SA_ARN"
  }
}
EOF
)
    aws_safe_create "create-configuration-set-event-destination ${setname}" "AlreadyExists|already exists" \
        aws sesv2 create-configuration-set-event-destination \
            --configuration-set-name "$setname" \
            --event-destination-name "qleex-${ENV}-events-to-yds" \
            --event-destination "$DEST_PAYLOAD"
done

echo
echo "✓ Postbox provisioning complete."
echo "  Next steps:"
echo "    1. Publish DKIM CNAMEs from .secrets/${ENV}/postbox-identity.json in DNS."
echo "    2. Wait ≤10 min for Postbox to mark the domain VERIFIED."
echo "    3. Run ./deploy/scripts/check-email-dns.sh ${DOMAIN}"
echo "    4. Smoke-test: bootRun with prod-like-local + EMAIL_FEATURE_ENABLED_CATEGORIES=OTP"
