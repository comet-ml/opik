#!/usr/bin/env bash
# Black-box test of nginx/log-masking.conf: runs a built frontend image with each built-in access log format,
# sends requests carrying fake secrets and checks what nginx logged.
# Usage: ./test-nginx-log-masking.sh <image>
set -euo pipefail

image=${1:?usage: $0 <image>}
port=8080

# Like the Helm chart and compose server configs, this sets map_hash_bucket_size, which nginx only accepts before
# the first map: the image must still start with it. Their 64k header buffers allow the long URL case below.
workdir=$(mktemp -d)
container=""
trap '[[ -n "$container" ]] && docker rm -f "$container" >/dev/null; rm -rf "$workdir"' EXIT
cat > "$workdir/default.conf.template" <<'EOF'
map_hash_bucket_size 256;
client_header_buffer_size 16k;
large_client_header_buffers 4 64k;
server {
    listen ${NGINX_PORT} default_server;
    location / { return 204; }
}
EOF
chmod 644 "$workdir/default.conf.template"

# request URI | URI expected in the log. Secret values are FAKE*, and none may reach the log.
uri_cases=$(cat <<'EOF'
/t?apiKey=FAKE01&experimentKey=keep|/t?apiKey=REDACTED&experimentKey=keep
/t?resetToken=FAKE02|/t?resetToken=REDACTED
/t?cometApiKey=FAKE03&workspaceToken=FAKE04|/t?cometApiKey=REDACTED&workspaceToken=REDACTED
/t?a=keep&secretKey=FAKE05&b=keep|/t?a=keep&secretKey=REDACTED&b=keep
/t?api_key=FAKE06&API-KEY=FAKE07|/t?api_key=REDACTED&API-KEY=REDACTED
/t?apiKey=FAKE10&apiKey=FAKE11|/t?apiKey=REDACTED&apiKey=REDACTED
/t?apiKey=FAKE12&access_token=FAKE13&refresh_token=FAKE14|/t?REDACTED
/t?token=REDACTEDFAKE15|/t?token=REDACTED
/t?apiKey=|/t?apiKey=REDACTED
/t?redirect=%2Freset%3FresetToken%3DFAKE16|/t?REDACTED
/t?redirect=/reset%3FresetToken=FAKE17|/t?REDACTED
/t?redirect=%252Freset%253FresetToken%253DFAKE18|/t?REDACTED
/t?redirect=resetToken%3DFAKE26|/t?REDACTED
/t?next=%2Fa%26apiKey%3DFAKE19|/t?REDACTED
/t?workspaceName=ws&redirect=%2Fws%3Ftab%3D1|/t?workspaceName=ws&redirect=%2Fws%3Ftab%3D1
/t/plain/path|/t/plain/path
/t?filters=%5B%7B%22field%22%3A%22usage.total_tokens%22%2C%22operator%22%3A%22%3D%22%7D%5D|/t?filters=%5B%7B%22field%22%3A%22usage.total_tokens%22%2C%22operator%22%3A%22%3D%22%7D%5D
/t?search=why%3F%20tokens|/t?search=why%3F%20tokens
/t?redirect=%2Fx%3Fsession.token%3DFAKE33|/t?REDACTED
/t?r=/x?token=FAKE43|/t?r=/x?token=REDACTED
/t?a_token=FAKE40&r=/x?b_token=FAKE41&c_token=FAKE42|/t?REDACTED
/t/a&token=keep/b?z=keep|/t/a&token=keep/b?z=keep
EOF
)

# Referer header | referer expected in the log
referer_cases=$(cat <<'EOF'
https://host.example/l?resetToken=FAKE20&x=keep|https://host.example/l?resetToken=REDACTED&x=keep
https://host.example/l?next=%2Fa%3FapiKey%3DFAKE21|https://host.example/l?REDACTED
https://host.example/l?apiKey=FAKE27&x=keep&token=FAKE28|https://host.example/l?apiKey=REDACTED&x=keep&token=REDACTED
https://host.example/l?next=resetToken%3DFAKE32|https://host.example/l?REDACTED
https://host.example/p/traces?traces_filters=%5B%7B%22field%22%3A%22usage.prompt_tokens%22%2C%22operator%22%3A%22%3E%3D%22%7D%5D|https://host.example/p/traces?traces_filters=%5B%7B%22field%22%3A%22usage.prompt_tokens%22%2C%22operator%22%3A%22%3E%3D%22%7D%5D
EOF
)

# 8 KB of encoded "?" after a secret makes backtracking patterns exceed PCRE's match limit, and nginx then logs the
# unmasked value. Linear patterns mask it.
pad=$(printf '%%3f%.0s' $(seq 2600))
uri_cases+=$'\n'"/t?next=%2Fx%3FapiKey=FAKE24&pad=$pad|/t?REDACTED"
referer_cases+=$'\n'"https://host.example/l?next=%2Fx%3FapiKey=FAKE25&pad=$pad|https://host.example/l?REDACTED"

# Fake passwords, kept out of the tables above so the scanner exemption can sit on their own lines.
uri_cases+=$'\n''/t?password=FAKE08&passwd=FAKE09|/t?password=REDACTED&passwd=REDACTED' # betterleaks:allow fake value
referer_cases+=$'\n''https://host.example/l?apiKey=FAKE29&secret=FAKE30&password=FAKE31|https://host.example/l?REDACTED' # betterleaks:allow fake value

# Request target sent verbatim: malformed ones nginx rejects before parsing, and absolute-form ones | request line
# expected in the log
target_cases=$(cat <<'EOF'
/a b?apiKey=FAKE22|GET /a b?REDACTED
/../../etc/passwd|GET /../../etc/passwd HTTP/1.1
/a b?x=keep|GET /a b?x=keep HTTP/1.1
http://abs.example/abs?apiKey=FAKE34|GET http://abs.example/abs?apiKey=REDACTED HTTP/1.1
http://user:FAKE35@h.example/x|GET http://REDACTED@h.example/x HTTP/1.1
http://user:FAKE36@h.example/x?token=FAKE37|GET http://REDACTED@h.example/x?REDACTED
/x?token=FAKE38#FAKE39|GET /x?token=REDACTED HTTP/1.1
EOF
)

# A 60 KB run of secret words without "=", half of them after a raw "?", makes backtracking patterns quadratic (about
# 0.4 s per request); linear ones take a few milliseconds. nginx writes the log line after the response, so the cost
# shows in the time to serve a second request on the same connection. The run goes in both the URI and the Referer,
# and a slow attempt is retried, so only a consistently slow pattern fails.
long_words=$(printf 'tokenx%.0s' $(seq 5000))$(printf '?tokenx%.0s' $(seq 4200))
long_uri="/long?apiKey=FAKE23&$long_words"
long_expected="/long?apiKey=REDACTED&$long_words"
long_budget=0.15

failures=0
fail() { echo "FAIL [$format] $*"; failures=$((failures + 1)); }

# nginx can't share a pattern between maps, so every rule that matches secret names repeats the list: they must all
# match.
format=config
secret_names='api[_-]?key|token|secret|passw(?:or)?d'
conf=$(docker run --rm --entrypoint cat "$image" /etc/nginx/log-masking.conf 2>/dev/null || true)
rules=$({ grep '"~\*' <<< "$conf" || true; } | grep -cE 'api|token|secret|passw' || true)
[[ $rules -gt 0 && $(grep -cF "$secret_names" <<< "$conf" || true) -eq $rules ]] ||
    fail "not every rule in log-masking.conf uses the secret-name list '$secret_names'"

# Every log format in the image must log the masked variables: any variable holding the raw query would undo them.
formats=$(docker run --rm --entrypoint sh "$image" -c 'cat /etc/nginx/nginx.conf /etc/nginx/templates/*.template' \
    2>/dev/null || true)
# shellcheck disable=SC2016  # literal $ names in the grep pattern, not expansions
raw=$(awk '/log_format/ { f = 1 } f { print } f && /;[[:space:]]*$/ { f = 0 }' <<< "$formats" |
    { grep -oE '\$(request|request_uri|http_referer|args|query_string|arg_[A-Za-z0-9_]+)\b' || true; } | sort -u | tr '\n' ' ')
[[ $formats == *log_format* && -z $raw ]] ||
    fail "the image's log formats must log \$log_request, \$log_uri and \$log_referer, not raw: ${raw:-no log_format found}"

for format in logger-json main; do
    container=$(docker run -d -p "127.0.0.1::$port" -e NGINX_PORT=$port -e NGINX_ACCESS_LOG_FORMAT="$format" \
        -v "$workdir/default.conf.template:/etc/nginx/templates/default.conf.template:ro" "$image")
    # docker port can be empty for a moment after docker run -d, so read it again on every attempt.
    for _ in $(seq 30); do
        host_port=$(docker port "$container" "$port" 2>/dev/null | head -1 | sed 's/.*://' || true)
        base="http://127.0.0.1:$host_port"
        [[ -n $host_port ]] && curl -sf -o /dev/null "$base/ready" && break
        sleep 1
    done
    if [[ -z $host_port ]] || ! curl -sf -o /dev/null "$base/ready"; then
        fail "nginx did not start (published port: ${host_port:-none}):"; docker logs "$container" 2>&1 | tail -5
        docker rm -f "$container" >/dev/null; container=""; continue
    fi

    # Each case gets its own path (/t1, /r1, ...): workers log concurrently, so lines are matched by path, not order.
    i=0
    while IFS='|' read -r uri _; do i=$((i + 1)); curl -s -o /dev/null "$base/t$i${uri#/t}"; done <<< "$uri_cases"
    i=0
    while IFS='|' read -r referer _; do
        i=$((i + 1)); curl -s -o /dev/null -H "Referer: $referer" "$base/r$i"
    done <<< "$referer_cases"
    while IFS='|' read -r target _; do curl -s -o /dev/null --request-target "$target" "$base/"; done <<< "$target_cases"
    for attempt in 1 2 3; do
        read -r _ long_time reused <<< "$(curl -s -o /dev/null -o /dev/null -H "Referer: https://host.example$long_uri" \
            -w '%{time_total} %{num_connects} ' "$base$long_uri" "$base/next" | awk '{ print $1, $3, $4 }')"
        [[ $reused == 0 ]] && awk -v t="$long_time" -v b="$long_budget" 'BEGIN { exit !(t < b) }' && break
    done
    sleep 1
    logs=$(docker logs "$container" 2>/dev/null)
    errors=$(docker logs "$container" 2>&1 >/dev/null)
    docker rm -f "$container" >/dev/null; container=""

    # Each logged request as request, uri and referer separated by \x1f, without /ready and /next.
    if [[ $format == logger-json ]]; then
        logged=$({ grep '^{' <<< "$logs" || true; } |
            jq -r 'select(.uri != "/ready" and .uri != "/next") | [.request, .uri, .http_referer] | join("\u001f")')
    else
        logged=$(sed -nE 's/^[^"]*"([^"]*)" [0-9]+ [0-9]+ "([^"]*)".*$/\1\t\2/p' <<< "$logs" |
            awk -F'\t' -v OFS=$'\x1f' '{ split($1, r, " ") } r[2] != "/ready" && r[2] != "/next" { print $1, r[2], $2 }')
    fi
    # The logged entry whose uri has path $1; masking never changes the path.
    entry() { awk -F$'\x1f' -v p="$1" '{ split($2, u, "?") } u[1] == p' <<< "$logged" | head -1; }

    sent=0
    while IFS='|' read -r uri expected; do
        sent=$((sent + 1)); expected="/t$sent${expected#/t}"
        IFS=$'\x1f' read -r request logged_uri _ <<< "$(entry "${expected%%\?*}")"
        [[ $logged_uri == "$expected" ]] || fail "uri for ${uri:0:80}: got '${logged_uri:0:80}', want '$expected'"
        [[ $request == "GET $expected HTTP/1.1" ]] || fail "request for ${uri:0:80}: got '${request:0:80}'"
    done <<< "$uri_cases"
    i=0
    while IFS='|' read -r referer expected; do
        i=$((i + 1)); sent=$((sent + 1))
        IFS=$'\x1f' read -r _ _ logged_referer <<< "$(entry "/r$i")"
        [[ $logged_referer == "$expected" ]] ||
            fail "referer ${referer:0:80}: got '${logged_referer:0:80}', want '$expected'"
    done <<< "$referer_cases"
    while IFS='|' read -r target expected; do
        sent=$((sent + 1))
        awk -F$'\x1f' -v r="$expected" '$1 == r { found = 1 } END { exit !found }' <<< "$logged" ||
            fail "request line for $target: no '$expected' logged"
    done <<< "$target_cases"
    sent=$((sent + attempt))
    IFS=$'\x1f' read -r request _ <<< "$(entry /long)"
    [[ $request == "GET $long_expected HTTP/1.1" ]] || fail "60 KB URI not masked as expected"
    [[ $reused == 0 ]] || fail "the timing request opened a new connection, so it did not wait for the log phase"
    awk -v t="$long_time" -v b="$long_budget" 'BEGIN { exit !(t < b) }' ||
        fail "logging a 60 KB URI took ${long_time}s in 3 attempts, budget ${long_budget}s: a masking pattern backtracks"

    [[ $(wc -l <<< "$logged") -eq $sent ]] || fail "logged $(wc -l <<< "$logged") requests, sent $sent"
    if grep -q FAKE <<< "$logs"; then fail "a fake secret reached the log"; fi
    if grep -qE 'pcre2?_(match|exec)\(\) failed' <<< "$errors"; then fail "a masking pattern hit PCRE's match limit"; fi
done

if [[ $failures -gt 0 ]]; then
    echo "$failures failure(s)"
    exit 1
fi
echo "log masking: all cases passed for logger-json and main"
