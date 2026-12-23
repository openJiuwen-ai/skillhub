#!/bin/sh
# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.
set -eu
cd "$(dirname "$0")/../../frontend/nginx"
check() (
    SKILLHUB_PUBLIC_ORIGIN=$1
    . ./15-market-origin.envsh
    [ "$SKILLHUB_PROXY_HOST" = "$2" ]
    [ "$SKILLHUB_PROXY_PROTO" = "$3" ]
    [ "$SKILLHUB_PROXY_PORT" = "$4" ]
)
check "" '$host' '$scheme' '$server_port'
check https://hub.example:8097 hub.example:8097 https 8097
check https://10.0.0.1 10.0.0.1 https 443
for bad in 'http://hub.test' 'https://bad;host' 'https://host/path' 'https://host:65536' 'https://x@y'; do
    if (SKILLHUB_PUBLIC_ORIGIN=$bad; . ./15-market-origin.envsh) 2>/dev/null; then
        echo "Accepted invalid origin" >&2
        exit 1
    fi
done
for template in default.root.conf.template default.hub.conf.template; do
    grep -Fq 'proxy_set_header Host ${SKILLHUB_PROXY_HOST};' "$template"
    grep -Fq 'proxy_set_header X-Forwarded-Proto ${SKILLHUB_PROXY_PROTO};' "$template"
    grep -Fq 'proxy_read_timeout 600s;' "$template"
    grep -Fq 'proxy_request_buffering off;' "$template"
done
echo 'Market proxy settings passed'
