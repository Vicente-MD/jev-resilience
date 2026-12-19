#!/bin/sh
# Usage: sh examples/payment-service/check-demo.sh [port]

port=${1:-8080}

check_status() {
    path=$1
    expected=$2

    if ! actual=$(curl -sS --connect-timeout 2 --max-time 5 \
        -o /dev/null -w '%{http_code}' "http://127.0.0.1:$port$path"); then
        printf '%s expected=%s actual=%s (request failed)\n' \
            "$path" "$expected" "${actual:-000}" >&2
        return 1
    fi

    printf '%s expected=%s actual=%s\n' "$path" "$expected" "$actual"
    [ "$actual" = "$expected" ]
}

result=0
check_status /fake-downstream/payments/demo 200 || result=1
check_status /payments/demo 503 || result=1
check_status /payments/settled 200 || result=1
check_status /payments/declined 200 || result=1
exit "$result"
