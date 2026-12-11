#!/usr/bin/env bash
# =============================================================================
# 전체 실가동 검증 스크립트 (E2E)
#
# 실제 API 호출 → DB / Redis / Kafka에 반영됐는지 각각 직접 조회해서 단언한다.
# 절대값이 아닌 "전후 차이"로 판정하므로 앱을 재시작하지 않고 여러 번 실행해도 된다.
#
# 사전 조건 (docs/verification-guide.md 1장)
#   docker compose -f docker-compose.yml up -d mysql
#   docker compose -f docker-compose-kafka.yml up -d
#   docker run -d --name redis-loadtest -p 6379:6379 redis:7-alpine   (또는 docker start redis-loadtest)
#   ./gradlew bootRun --args='--spring.profiles.active=loadtest'
#
# 사용법
#   ./scripts/e2e-verify.sh                 # 기본 http://localhost:8080
#   B=http://localhost:8081 ./scripts/e2e-verify.sh
#   APP_LOG=app.log ./scripts/e2e-verify.sh # 앱 로그 경로를 주면 컨슈머 실처리까지 검증 (12장)
#   REDIS_C=redis-7001 REDIS_ARGS="-c -p 7001" ./scripts/e2e-verify.sh   # Redis 클러스터(local 프로파일) 검증
# =============================================================================
set -uo pipefail
# 끝까지 실행되지 않으면 실패(2)로 끝낸다. macOS 기본 bash 3.2는 "unbound variable" 같은 오류로 스크립트가 중간에 멈춰도
# 종료 코드가 0이라, 결과 줄 없이 끝난 실행이 성공처럼 보였다 (실측: 8장에서 멈췄는데 exit 0).
COMPLETED=0
trap 'if [[ $COMPLETED != 1 ]]; then printf "\n\033[31m== E2E가 끝까지 실행되지 않았습니다 (중간 오류). 위 로그를 확인하세요\033[0m\n"; exit 2; fi' EXIT
# 주의: macOS 기본 bash 3.2는 "$(... \"json\" ...)"처럼 명령 치환 안에 이스케이프된 JSON을 넣으면
# 인자를 잘못 파싱한다(요청 본문이 깨지고 비교값까지 오염돼 거짓 PASS). 본문은 항상 변수에 먼저 담는다.

B=${B:-http://localhost:8080}
MYSQL_C=${MYSQL_C:-ecommerce-spring-boot-mysql-1}
REDIS_C=${REDIS_C:-redis-loadtest}
# 클러스터 검증: REDIS_C=redis-7001 REDIS_ARGS="-c -p 7001" (-c는 다른 노드로의 리다이렉트를 따라감)
REDIS_ARGS=${REDIS_ARGS:-}
KAFKA_C=${KAFKA_C:-kafka}
TODAY=$(date +%F)
BASE=$(( (RANDOM % 9000 + 1000) * 10 ))    # 실행마다 다른 사용자 ID 대역 (10,000 ~ 105,030)
# macOS seq는 1,000,000 이상을 지수 표기(1.0006e+06)로 출력해 URL의 userId가 깨진다.
# ID 대역을 100만 미만으로 두고, seq도 항상 정수로 출력하게 감싼다.
seq() { command seq -f '%.0f' "$@"; }

APP_LOG=${APP_LOG:-}
LOG_START=0; [[ -n "$APP_LOG" && -f "$APP_LOG" ]] && LOG_START=$(wc -l < "$APP_LOG")
ORDERS_OK=0   # 성공한 주문 수 (데이터 플랫폼 컨슈머 수신 건수와 대조)

PASS=0; FAIL=0; FAILED=()
green() { printf '\033[32m%s\033[0m' "$1"; }
red()   { printf '\033[31m%s\033[0m' "$1"; }
section() { printf '\n\033[1m== %s\033[0m\n' "$1"; }
ok()   { PASS=$((PASS+1)); echo "  $(green PASS) $1"; }
ng()   { FAIL=$((FAIL+1)); FAILED+=("$1"); echo "  $(red FAIL) $1"; }
check() { # check "설명" 실제값 기대값
  if [[ "$2" == "$3" ]]; then ok "$1 ($2)"; else ng "$1 — 기대 [$3] 실제 [$2]"; fi
}

sql()   { docker exec "$MYSQL_C" mysql -uapplication -papplication homeplus -N -e "$1" 2>/dev/null | tr -d '\r'; }
rcli()  { docker exec "$REDIS_C" redis-cli $REDIS_ARGS "$@" | tr -d '\r'; }
offsets() { docker exec "$KAFKA_C" kafka-get-offsets --bootstrap-server kafka:29092 --topic "$1" 2>/dev/null \
            | awk -F: '{s+=$3} END{print s+0}'; }
lag_once() { docker exec "$KAFKA_C" kafka-consumer-groups --bootstrap-server kafka:29092 --describe --group "$1" 2>/dev/null \
        | awk -v t="$2" '$2==t && $6 ~ /^[0-9]+$/ {s+=$6} END{print s+0}'; }
# auto-commit 주기(1초) 때문에 처리 직후엔 LAG이 남아 보인다 → 최대 15초 동안 0이 되는지 확인
lag() { local l; for _ in $(seq 1 15); do l=$(lag_once "$1" "$2"); [[ $l == 0 ]] && break; sleep 1; done; echo "$l"; }

get()  { curl -s "$B$1"; }
post() { curl -s -X POST "$B$1" -H 'Content-Type: application/json' -d "${2:-}"; }
code() { curl -s -o /dev/null -w '%{http_code}' -X "$1" "$B$2" -H 'Content-Type: application/json' ${3:+-d "$3"}; }
num()  { awk '{printf "%d", $1}'; }   # 50000.00 → 50000

balance() { get "/api/v1/users/$1/balance" | jq -r '.data.balance' | num; }
stock()   { get "/api/v1/products/$1" | jq -r '.data.stockQuantity'; }
# 랭킹 ZSet 멤버는 JSON 직렬화돼 따옴표 포함 문자열("2")로 저장된다
zscore()  { local s; s=$(rcli zscore "ranking:{product}:daily:$TODAY" "\"$1\""); echo "${s:-0}" | num; }
errcode() { post "$1" "$2" | jq -r '.error.code'; }

# -----------------------------------------------------------------------------
section "0. 인프라 / 앱 기동"
for c in "$MYSQL_C" "$REDIS_C" "$KAFKA_C"; do
  check "컨테이너 $c 실행 중" "$(docker inspect -f '{{.State.Running}}' "$c" 2>/dev/null)" "true"
done
check "앱 응답 (GET /api/v1/products)" "$(code GET /api/v1/products)" "200"
check "Swagger 스펙 (GET /api-docs)" "$(code GET /api-docs)" "200"
check "Swagger UI" "$(curl -s -o /dev/null -L -w '%{http_code}' "$B/swagger-ui.html")" "200"
check "Redis PING" "$(rcli ping)" "PONG"
for t in coupon-issue order-completed; do
  check "Kafka 토픽 $t 파티션 수" "$(docker exec "$KAFKA_C" kafka-topics --bootstrap-server kafka:29092 --describe --topic $t 2>/dev/null | grep -c 'Partition:')" "3"
done

# -----------------------------------------------------------------------------
section "1. 잔액 충전 / 조회 (UC-1)"
U=$((BASE+1))
check "신규 사용자 잔액 조회 → 0" "$(balance $U)" "0"
check "GET 조회가 행을 만들지 않음 (readOnly 회귀)" "$(sql "SELECT COUNT(*) FROM user_balances WHERE user_id=$U")" "0"
check "충전 50,000 → 201" "$(code POST /api/v1/users/$U/balance/charge '{"amount":50000}')" "201"
check "충전 후 잔액" "$(balance $U)" "50000"
check "충전 이력 CHARGE 기록 (같은 트랜잭션)" \
  "$(sql "SELECT COUNT(*) FROM balance_histories WHERE user_id=$U AND transaction_type='CHARGE'")" "1"
check "최소 금액 미만 충전 → 400" "$(code POST /api/v1/users/$U/balance/charge '{"amount":500}')" "400"
check "실패 충전은 잔액 불변" "$(balance $U)" "50000"

# -----------------------------------------------------------------------------
section "2. 상품 조회 / 캐시 (UC-2)"
rcli del "products::2" >/dev/null
get /api/v1/products/2 >/dev/null
check "상품 상세 조회 후 캐시 키 products::2 생성" "$(rcli exists 'products::2')" "1"
check "캐시 TTL 설정됨 (>0)" "$([[ $(rcli ttl 'products::2') -gt 0 ]] && echo yes)" "yes"
check "인기 상품 조회 → 200" "$(code GET /api/v1/products/popular)" "200"
check "재고 확인 → 200" "$(code GET '/api/v1/products/2/stock?quantity=1')" "200"
check "없는 상품 → 404" "$(code GET /api/v1/products/99999)" "404"

# -----------------------------------------------------------------------------
section "3. 쿠폰 발급 — 동기 (UC-3)"
U=$((BASE+2))
J="{\"userId\":$U}"
R=$(post /api/v1/coupons/4/issue "$J")
check "쿠폰 4 발급 성공" "$(echo "$R" | jq -r '.success')" "true"
check "중복 발급 차단" "$(errcode /api/v1/coupons/4/issue "$J")" "COUPON_ALREADY_ISSUED"
check "만료 쿠폰 차단" "$(errcode /api/v1/coupons/6/issue "$J")" "COUPON_EXPIRED"
check "DB 보유 쿠폰 1건 (유니크 보장)" "$(sql "SELECT COUNT(*) FROM user_coupons WHERE user_id=$U")" "1"
check "보유 쿠폰 조회 API" "$(get /api/v1/coupons/users/$U | jq '.data | length')" "1"

# -----------------------------------------------------------------------------
section "4. 주문 / 결제 — 원자성 + AFTER_COMMIT (UC-4)"
# U는 3장에서 쿠폰 4를 보유
post /api/v1/users/$U/balance/charge '{"amount":1000000}' >/dev/null
B0=$(balance $U); S0=$(stock 2); Z0=$(zscore 2); O0=$(offsets order-completed)
J="{\"userId\":$U,\"items\":[{\"productId\":2,\"quantity\":3}],\"couponId\":4}"
R=$(post /api/v1/orders "$J")
check "쿠폰 적용 주문 성공" "$(echo "$R" | jq -r '.data.status')" "COMPLETED"
[[ $(echo "$R" | jq -r '.data.status') == COMPLETED ]] && ORDERS_OK=$((ORDERS_OK+1))
FINAL=$(echo "$R" | jq -r '.data.finalAmount' | num)
DISC=$(echo "$R" | jq -r '.data.discountAmount' | num)
check "할인 적용됨 (>0)" "$([[ $DISC -gt 0 ]] && echo yes)" "yes"
check "잔액 차감 = finalAmount" "$(( B0 - $(balance $U) ))" "$FINAL"
check "재고 3 차감" "$(( S0 - $(stock 2) ))" "3"
check "쿠폰 USED 처리" "$(sql "SELECT status FROM user_coupons WHERE user_id=$U AND coupon_id=4")" "USED"
check "결제 이력 PAYMENT 기록" "$(sql "SELECT COUNT(*) FROM balance_histories WHERE user_id=$U AND transaction_type='PAYMENT'")" "1"
sleep 2
check "AFTER_COMMIT: 랭킹 점수 +3" "$(( $(zscore 2) - Z0 ))" "3"
check "AFTER_COMMIT: order-completed 오프셋 +1" "$(( $(offsets order-completed) - O0 ))" "1"

# 롤백: 재고 초과 → 어떤 쓰기도, 어떤 이벤트도 남지 않아야 한다
B0=$(balance $U); S0=$(stock 2); Z0=$(zscore 2); O0=$(offsets order-completed)
J="{\"userId\":$U,\"items\":[{\"productId\":2,\"quantity\":9999}]}"
check "재고 초과 주문 → INSUFFICIENT_STOCK" "$(errcode /api/v1/orders "$J")" "INSUFFICIENT_STOCK"
sleep 2
check "롤백: 잔액 불변" "$(balance $U)" "$B0"
check "롤백: 재고 불변" "$(stock 2)" "$S0"
check "롤백: 랭킹 불변 (유령 이벤트 없음)" "$(zscore 2)" "$Z0"
check "롤백: Kafka 오프셋 불변 (유령 이벤트 없음)" "$(offsets order-completed)" "$O0"

U2=$((BASE+3))  # 잔액 부족
J="{\"userId\":$U2,\"items\":[{\"productId\":9,\"quantity\":1}]}"
check "잔액 부족 주문 → INSUFFICIENT_BALANCE" "$(errcode /api/v1/orders "$J")" "INSUFFICIENT_BALANCE"
ORDER_ID=$(echo "$R" | jq -r '.data.orderId')
check "주문 단건 조회" "$(code GET /api/v1/orders/$ORDER_ID)" "200"
check "사용자 주문 목록 조회" "$(get /api/v1/orders/users/$U | jq '.data | length >= 1')" "true"

# -----------------------------------------------------------------------------
section "5. 쿠폰 발급 — 비동기 Redis + Kafka (UC-5)"
U=$((BASE+4))
post /api/v1/coupons/async/1/initialize-stock >/dev/null
RS0=$(rcli get coupon:stock:1)
J="{\"userId\":$U,\"couponId\":1}"
R=$(post /api/v1/coupons/async/issue "$J")
RID=$(echo "$R" | jq -r '.data.requestId')
check "즉시 응답 PENDING" "$(echo "$R" | jq -r '.data.status')" "PENDING"
check "Redis 재고 DECR -1" "$(( RS0 - $(rcli get coupon:stock:1) ))" "1"
check "Redis 발급 Set 등록" "$(rcli sismember coupon:issued:1 $U)" "1"
ST=PENDING
for _ in $(seq 1 20); do
  ST=$(get /api/v1/coupons/async/status/$RID | jq -r '.data.status'); [[ $ST != PENDING ]] && break; sleep 0.5
done
check "Consumer 처리 후 COMPLETED" "$ST" "COMPLETED"
check "issuedCouponId 채워짐" "$(get /api/v1/coupons/async/status/$RID | jq -r '.data.issuedCouponId != null')" "true"
check "DB user_coupons 영속화" "$(sql "SELECT COUNT(*) FROM user_coupons WHERE user_id=$U AND coupon_id=1")" "1"
RS1=$(rcli get coupon:stock:1)
RS_BEFORE_REINIT=$(rcli get coupon:stock:1)
post /api/v1/coupons/async/1/initialize-stock >/dev/null
check "재고 재적재가 운영 중인 Redis 재고를 덮어쓰지 않음 (SET NX)" "$(rcli get coupon:stock:1)" "$RS_BEFORE_REINIT"
check "같은 사용자 재요청 차단" "$(errcode /api/v1/coupons/async/issue "$J")" "COUPON_ALREADY_ISSUED"
check "거절된 요청이 재고를 바꾸지 않음" "$(rcli get coupon:stock:1)" "$RS1"
check "거절된 요청이 기존 발급 기록을 지우지 않음" "$(rcli sismember coupon:issued:1 $U)" "1"
check "세 번째 요청도 차단 (발급 기록 유지)" "$(errcode /api/v1/coupons/async/issue "$J")" "COUPON_ALREADY_ISSUED"

# -----------------------------------------------------------------------------
section "6. 동시성 — 선착순 쿠폰 동기 (분산락 + 유니크)"
REM=$(sql "SELECT total_quantity - issued_quantity FROM coupons WHERE id=3")
C0=$(sql "SELECT COUNT(*) FROM user_coupons WHERE coupon_id=3")
seq $((BASE+1000)) $((BASE+1029)) | xargs -P 30 -I{} curl -s -o /dev/null \
  -X POST "$B/api/v1/coupons/3/issue" -H 'Content-Type: application/json' -d '{"userId":{}}'
EXP=$(( REM < 30 ? REM : 30 ))
check "30명 동시 요청 → 잔여($REM)만큼만 발급" "$(( $(sql "SELECT COUNT(*) FROM user_coupons WHERE coupon_id=3") - C0 ))" "$EXP"
check "발급 수량이 총량 이하" "$(sql "SELECT issued_quantity <= total_quantity FROM coupons WHERE id=3")" "1"
check "issued_quantity = 실제 발급 행 수 (초과 발급 0)" \
  "$(sql "SELECT issued_quantity = (SELECT COUNT(*) FROM user_coupons WHERE coupon_id=3) FROM coupons WHERE id=3")" "1"

# -----------------------------------------------------------------------------
section "7. 동시성 — 선착순 쿠폰 비동기 (Redis DECR)"
C0=$(sql "SELECT COUNT(*) FROM user_coupons WHERE coupon_id=2")
I0=$(rcli scard coupon:issued:2)
rcli set coupon:stock:2 10 EX 2592000 >/dev/null   # 앱과 같은 30일 TTL
seq $((BASE+2000)) $((BASE+2029)) | xargs -P 30 -I{} curl -s -o /dev/null \
  -X POST "$B/api/v1/coupons/async/issue" -H 'Content-Type: application/json' -d '{"userId":{},"couponId":2}'
check "Redis 재고 0 (음수도, 복원도 아님)" "$(rcli get coupon:stock:2)" "0"
check "Redis 발급 Set +10" "$(( $(rcli scard coupon:issued:2) - I0 ))" "10"
sleep 5
check "Kafka 경유 DB 반영 +10" "$(( $(sql "SELECT COUNT(*) FROM user_coupons WHERE coupon_id=2") - C0 ))" "10"
seq $((BASE+2100)) $((BASE+2119)) | xargs -P 20 -I{} curl -s -o /dev/null \
  -X POST "$B/api/v1/coupons/async/issue" -H 'Content-Type: application/json' -d '{"userId":{},"couponId":2}'
check "소진 후 추가 20건 → 재고 그대로 0, 발급 Set 그대로" "$(rcli get coupon:stock:2)/$(( $(rcli scard coupon:issued:2) - I0 ))" "0/10"
check "coupon-issue 컨슈머 LAG 0" "$(lag coupon-issue-consumer-group coupon-issue)" "0"
# 과거: 컨슈머가 issued_quantity를 올리지 않아 비동기 발급분이 수량에 반영되지 않았다 (쿠폰 2: 20장 발급, 수량 0)
check "모든 쿠폰: issued_quantity = 실제 발급 행 수 (동기·비동기 공통 기준)" \
  "$(sql "SELECT COUNT(*) FROM coupons c WHERE c.issued_quantity <> (SELECT COUNT(*) FROM user_coupons uc WHERE uc.coupon_id = c.id)")" "0"
check "모든 쿠폰: 발급 수량이 총량 이하" "$(sql "SELECT COUNT(*) FROM coupons WHERE issued_quantity > total_quantity")" "0"

# -----------------------------------------------------------------------------
section "8. 동시성 — 주문 재고 (상품 단위 분산락)"
S0=$(stock 1)
for u in $(seq $((BASE+3001)) $((BASE+3005))); do   # 1회 충전 한도 100만 → 5회 = 500만 (노트북 3대 450만)
  for _ in 1 2 3 4 5; do post /api/v1/users/$u/balance/charge '{"amount":1000000}' >/dev/null; done
done
OK_CNT=$(seq $((BASE+3001)) $((BASE+3005)) | xargs -P 5 -I{} curl -s -o /dev/null -w '%{http_code}\n' \
  -X POST "$B/api/v1/orders" -H 'Content-Type: application/json' \
  -d '{"userId":{},"items":[{"productId":1,"quantity":3}]}' | grep -c '^201$')
S1=$(stock 1)
ORDERS_OK=$((ORDERS_OK+OK_CNT))
check "재고 감소 = 성공 건수 × 3 (성공 ${OK_CNT}건)" "$(( S0 - S1 ))" "$(( OK_CNT * 3 ))"
check "재고 음수 아님" "$([[ $S1 -ge 0 ]] && echo yes)" "yes"
check "가능한 최대치만큼 판매 (min(5, 재고/3))" "$OK_CNT" "$(( S0/3 < 5 ? S0/3 : 5 ))"

# -----------------------------------------------------------------------------
section "8-2. 동시성 — 상품 구성이 다른 주문이 같은 상품을 동시에 구매"
# 모든 주문의 상품 목록이 같으면 락 키도 같아 문제가 드러나지 않는다.
# [9]와 [8,9]처럼 목록은 다르고 상품이 겹치는 경우, 과거에는 락 키가 달라 차감이 사라졌다.
SOLD9_0=$(sql "SELECT COALESCE(SUM(quantity),0) FROM order_items WHERE product_id=9")
SOLD8_0=$(sql "SELECT COALESCE(SUM(quantity),0) FROM order_items WHERE product_id=8")
S9=$(stock 9); S8=$(stock 8)
for u in $(seq $((BASE+5001)) $((BASE+5040))); do
  post /api/v1/users/$u/balance/charge '{"amount":1000000}' >/dev/null
done
OVERLAP=$( (for u in $(seq $((BASE+5001)) $((BASE+5020))); do echo "$u 9"; done
            for u in $(seq $((BASE+5021)) $((BASE+5040))); do echo "$u 8,9"; done) | xargs -P 40 -L1 sh -c '
  if [ "$1" = "9" ]; then body="{\"userId\":$0,\"items\":[{\"productId\":9,\"quantity\":1}]}"
  else body="{\"userId\":$0,\"items\":[{\"productId\":8,\"quantity\":1},{\"productId\":9,\"quantity\":1}]}"; fi
  curl -s -o /dev/null -w "%{http_code}\n" -X POST '"$B"'/api/v1/orders -H "Content-Type: application/json" -d "$body"')
OK_CNT=$(echo "$OVERLAP" | grep -c '^201$')
ORDERS_OK=$((ORDERS_OK+OK_CNT))
SOLD9=$(( $(sql "SELECT COALESCE(SUM(quantity),0) FROM order_items WHERE product_id=9") - SOLD9_0 ))
SOLD8=$(( $(sql "SELECT COALESCE(SUM(quantity),0) FROM order_items WHERE product_id=8") - SOLD8_0 ))
# 재고가 바닥나면 일부는 정상적으로 실패한다. 핵심은 성공 수가 아니라 "재고 감소 = 판매 수량" 불변식
check "겹치는 주문 처리됨 (40건 중 성공 ${OK_CNT}건)" "$([[ $OK_CNT -gt 0 ]] && echo yes)" "yes"
check "상품 9: 재고 감소 = 판매 수량 (차감 분실 0)" "$(( S9 - $(stock 9) ))" "$SOLD9"
check "상품 8: 재고 감소 = 판매 수량" "$(( S8 - $(stock 8) ))" "$SOLD8"

# -----------------------------------------------------------------------------
section "8-3. 동시성 — 같은 사용자가 서로 다른 상품을 동시에 주문 (잔액·쿠폰)"
# 상품이 달라 상품 락은 겹치지 않는다. 같은 사용자의 잔액·쿠폰이라는 자원만 공유한다.
# 과거: 사용자 락이 없어 5건 425,000원 결제에 잔액 120,000원만 차감, 쿠폰 1장이 2건에 할인 적용
U=$((BASE+6001))
post /api/v1/users/$U/balance/charge '{"amount":1000000}' >/dev/null
B0=$(balance $U)
PAID_LIST=$(printf "2\n3\n5\n7\n9\n" | xargs -P 5 -I{} sh -c 'curl -s -X POST '"$B"'/api/v1/orders -H "Content-Type: application/json" \
  -d "{\"userId\":'"$U"',\"items\":[{\"productId\":{},\"quantity\":1}]}" | jq -r "select(.success) | .data.finalAmount"')
PAID=$(echo "$PAID_LIST" | awk 'NF{s+=$1} END{printf "%d", s}')
ORDERS_OK=$(( ORDERS_OK + $(echo "$PAID_LIST" | grep -c .) ))
check "잔액 감소 = 성공 주문 결제액 합계 (결제 ${PAID}원)" "$(( B0 - $(balance $U) ))" "$PAID"
check "결제 이력 합계 = 결제액 합계" \
  "$(sql "SELECT COALESCE(SUM(amount),0) FROM balance_histories WHERE user_id=$U AND transaction_type='PAYMENT'" | num)" "$PAID"

U=$((BASE+6002))
post /api/v1/users/$U/balance/charge '{"amount":1000000}' >/dev/null
J="{\"userId\":$U}"; post /api/v1/coupons/4/issue "$J" >/dev/null
DISCOUNT_LIST=$(printf "2\n3\n5\n" | xargs -P 3 -I{} sh -c 'curl -s -X POST '"$B"'/api/v1/orders -H "Content-Type: application/json" \
  -d "{\"userId\":'"$U"',\"items\":[{\"productId\":{},\"quantity\":1}],\"couponId\":4}" | jq -r "select(.success) | .data.discountAmount"')
DISCOUNTED=$(echo "$DISCOUNT_LIST" | awk 'NF && $1+0 > 0' | wc -l | tr -d ' ')
ORDERS_OK=$(( ORDERS_OK + $(echo "$DISCOUNT_LIST" | grep -c .) ))
check "쿠폰 1장으로 동시 주문 3건 → 할인 적용 1건" "$DISCOUNTED" "1"
check "쿠폰 상태 USED" "$(sql "SELECT status FROM user_coupons WHERE user_id=$U AND coupon_id=4")" "USED"

# -----------------------------------------------------------------------------
section "9. 동시성 — 같은 사용자 동시 충전 (Lost Update 방지)"
U=$((BASE+4001))
OK_CNT=$(seq 1 10 | xargs -P 10 -I{} curl -s -o /dev/null -w '%{http_code}\n' \
  -X POST "$B/api/v1/users/$U/balance/charge" -H 'Content-Type: application/json' -d '{"amount":10000}' | grep -c '^201$')
check "최종 잔액 = 성공 건수 × 10,000 (성공 ${OK_CNT}건, 나머지는 락 fail-fast)" "$(balance $U)" "$(( OK_CNT * 10000 ))"
check "이력 건수 = 성공 건수" "$(sql "SELECT COUNT(*) FROM balance_histories WHERE user_id=$U")" "$OK_CNT"
check "남은 분산락 없음" "$(rcli --scan --pattern 'ecommerce:user:*' | wc -l | tr -d ' ')" "0"

# -----------------------------------------------------------------------------
section "10. 조회 / 모니터링 API"
for p in /api/v1/ranking/products/daily /api/v1/ranking/products/weekly /api/v1/ranking/products/2/rank \
         /api/v1/coupons/available /api/v1/coupons/async/1/stock /api/monitoring/redis/status \
         /api/monitoring/redis/stats /api/monitoring/redis/locks /api/monitoring/redis/cache \
         /api/v1/users/$U/balance/history; do
  check "GET $p" "$(code GET "$p")" "200"
done
# 누적 상태(다른 실행에서 많이 팔린 상품)에 따라 상위권이 바뀌므로 순위가 아니라 "포함 여부"로 본다
# 3일 랭킹은 여러 키를 합치는 ZUNIONSTORE라 클러스터에서 키가 같은 슬롯에 있어야 동작한다.
# 실패하면 앱이 당일 랭킹으로 대체해 200이 나오므로, 합산 결과 키가 실제로 생겼는지로 확인한다
get /api/v1/ranking/products/weekly >/dev/null
check "3일 랭킹 합산 성공 (ZUNIONSTORE 결과 키 생성, 클러스터 CROSSSLOT 없음)" \
  "$(rcli exists "ranking:{product}:3days:$TODAY")" "1"
check "랭킹 API에 이번 실행에서 판매한 상품 2가 포함됨" \
  "$(get '/api/v1/ranking/products/daily?limit=100' | jq '[.data[].productId] | index(2) != null')" "true"
check "data-platform 컨슈머 order-completed LAG 0" "$(lag data-platform-consumer-group order-completed)" "0"

# -----------------------------------------------------------------------------
section "11. 오류 응답 상태 코드 (클라이언트 실수가 500이 되지 않아야 함)"
check "깨진 JSON → 400" "$(code POST /api/v1/orders '{broken')" "400"
check "필수 파라미터 누락 → 400" "$(code GET /api/v1/products/2/stock)" "400"
check "경로 변수 타입 오류 → 400" "$(code GET /api/v1/products/abc)" "400"
check "없는 경로 → 404" "$(code GET /api/no-such-path)" "404"
check "미지원 메서드 → 405" "$(code DELETE /api/v1/products/1)" "405"
check "깨진 JSON 응답도 공통 포맷" "$(post /api/v1/orders '{broken' | jq -r '.error.code')" "INVALID_PARAMETER"

# -----------------------------------------------------------------------------
# LAG 0은 "오프셋이 커밋됐다"일 뿐 "처리에 성공했다"가 아니다.
# 에러 핸들러는 재시도 소진 후 메시지를 건너뛰고 커밋하므로, 처리 실패도 LAG 0으로 보인다.
if [[ -n "$APP_LOG" && -f "$APP_LOG" ]]; then
  section "12. Kafka 컨슈머 실처리 (앱 로그 대조)"
  sleep 3
  NEWLOG=$(tail -n +"$((LOG_START+1))" "$APP_LOG")
  check "재시도 소진으로 버려진 메시지 없음" "$(echo "$NEWLOG" | grep -c 'exhausted for')" "0"
  check "리스너 호출 실패 없음" "$(echo "$NEWLOG" | grep -c 'Listener method could not be invoked')" "0"
  check "데이터 플랫폼 수신 건수 = 성공 주문 수" "$(echo "$NEWLOG" | grep -c '데이터 플랫폼 주문 완료 이벤트 수신')" "$ORDERS_OK"
  check "데이터 플랫폼 처리 완료 건수 = 성공 주문 수 (누락 없음)" \
    "$(echo "$NEWLOG" | grep '데이터 플랫폼 전송 완료' | grep -c 'amount=')" "$ORDERS_OK"
  # 과거에는 커밋 후 리스너가 직접 호출하는 경로가 하나 더 있어 주문 하나가 두 번 전송됐다
  check "외부 전송은 주문당 한 번 (경로 단일화)" "$(echo "$NEWLOG" | grep -c '데이터 플랫폼 전송 성공 - messageId')" "$ORDERS_OK"
  # 과거에는 이벤트의 주문 항목이 항상 빈 목록이었다 (items=0)
  check "전송 이벤트에 주문 항목 포함 (items=0 없음)" "$(echo "$NEWLOG" | grep '외부 API 전송' | grep -c 'items=0$')" "0"
  check "쿠폰 컨슈머 처리 실패 없음" "$(echo "$NEWLOG" | grep -c '쿠폰 발급 처리 실패')" "0"
else
  section "12. Kafka 컨슈머 실처리 — 건너뜀 (APP_LOG 미지정)"
fi

# -----------------------------------------------------------------------------
COMPLETED=1
printf '\n\033[1m== 결과: %s / %s 통과\033[0m\n' "$PASS" "$((PASS+FAIL))"
if (( FAIL > 0 )); then
  printf '실패 항목:\n'; printf '  - %s\n' "${FAILED[@]}"; exit 1
fi
