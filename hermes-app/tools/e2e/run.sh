#!/usr/bin/env bash
# Starts a real Hermes with a stand-in AI model on this computer and prints the settings the tests need. For CI.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
export HERMES_HOME=$(mktemp -d)
cat > "$HERMES_HOME/config.yaml" <<YAML
model: {default: stub, provider: custom, base_url: "http://127.0.0.1:9555/v1", api_key: local-test, context_length: 128000}
webapp: {enabled: true, host: 127.0.0.1, port: 9120, public_url: "http://hermes.test:9120"}
YAML
grep -q hermes.test /etc/hosts || echo "127.0.0.1 hermes.test" | sudo tee -a /etc/hosts >/dev/null
pw=$(python3 -c "import secrets; print(secrets.token_urlsafe(16))")
printf %s "$pw" | hermes webapp password --username tester --password-stdin >/dev/null
cd "$HERMES_HOME"
nohup python3 "$here/model.py" >model.log 2>&1 &
nohup hermes gateway run >gateway.log 2>&1 &
for _ in $(seq 60); do curl -sf http://hermes.test:9120/api/status >/dev/null && break; sleep 2; done
curl -s http://hermes.test:9120/api/status >/dev/null || { tail -30 gateway.log >&2; exit 1; }
echo "HERMES_E2E=http://hermes.test:9120"
echo "HERMES_E2E_LOGIN=$here/login.py"
echo "HERMES_E2E_HOME=$HERMES_HOME"
echo "HERMES_E2E_PW=$pw"
