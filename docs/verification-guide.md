# 실검증 가이드 (Redis + Kafka)

API 문서로 유스케이스를 실행하고, 그 순간 Redis와 Kafka에서 무슨 일이 일어나는지 직접 눈으로 확인하는 절차입니다.

---

## 0. 사전 준비

> **한 번에 전부 확인하려면**: 인프라와 앱을 띄운 뒤 `./scripts/e2e-verify.sh`를 실행하세요.
> 이 문서의 시나리오(UC-1~5, AFTER_COMMIT, 동시성, 오류 응답)를 실제 API로 호출하고 DB·Redis·Kafka를 직접 조회해 PASS/FAIL로 판정합니다.
> 앱 포트가 8080이 아니면 `B=http://localhost:8081 ./scripts/e2e-verify.sh`. 전후 차이로 판정하므로 여러 번 실행해도 됩니다.
> 아래는 각 단계를 손으로 따라가며 **왜 그렇게 동작하는지** 보는 절차입니다.

### 0-1. 인프라 기동

부하 테스트/실검증용으로는 **단일 Redis**를 씁니다. (클러스터를 쓰면 Lettuce가 도커 내부 IP로 재접속을 시도해 캐시·쿠폰 경로가 실패합니다. 자세한 배경은 이 문서 맨 아래 부록 참고)

```bash
# MySQL (이미 떠 있으면 생략)
docker compose -f docker-compose-local.yml up -d mysql

# 단일 Redis
docker run -d --name redis-loadtest -p 6379:6379 redis:7-alpine redis-server --appendonly no

# Kafka + Kafka UI
docker compose -f docker-compose-kafka.yml up -d
```

기동 확인:

```bash
docker exec redis-loadtest redis-cli ping              # → PONG
docker exec kafka kafka-topics --bootstrap-server kafka:29092 --list
#   → coupon-issue, order-completed, __consumer_offsets ...
```

> **주의**: Kafka CLI를 컨테이너 안에서 쓸 때는 `--bootstrap-server kafka:29092`(INTERNAL)를 씁니다.
> `localhost:29092`나 `localhost:9092`는 컨테이너 내부에서 동작하지 않습니다.
> 호스트(맥)에서 접속할 때는 `localhost:9092`(EXTERNAL)입니다.

### 0-2. 애플리케이션 실행

```bash
./gradlew bootRun --args='--spring.profiles.active=loadtest'
```

- `loadtest` 프로파일 = 단일 Redis(6379) + Kafka(9092) + MySQL(3306)
- `local` 프로파일 = Redis 클러스터(7001~7006). 장애 시연용 (아래 "클러스터로 검증할 때" 참고)
- 기본 포트는 **8080**입니다. 이미 사용 중이면 `--server.port=8081`을 덧붙이되,
  **Swagger UI도 같은 포트로 열어야 합니다.** 서로 다른 포트에서 열면 브라우저가 CORS로 차단합니다
  (예: 8080에서 연 Swagger가 8081로 요청 → 차단)

기동 로그에 `Started ServerApplication in ...`이 보이면 준비 완료입니다.

> **중요**: local·loadtest 프로파일은 `app.db.reset-on-start: true`라 **앱을 재시작하면 DB가 초기화**됩니다
> (Flyway가 DB를 비우고 `db/migration` 스크립트로 다시 만듭니다. 운영 설정에서는 이 옵션을 끄고 이력 기반으로 쌓습니다).
> Redis는 별도 컨테이너라 앱을 재시작해도 그대로 남아서, **캐시에 이전 DB의 재고가 남는** 식으로
> DB와 Redis 상태가 어긋납니다(실제로 이 때문에 재고 검증 4건이 실패한 적이 있습니다).
> **앱을 재시작할 때는 Redis도 함께 비우세요.**
>
> ```bash
> # 단일 Redis (loadtest)
> docker exec redis-loadtest redis-cli flushall
> # 클러스터 (local): 마스터마다 비워야 함. 장애 시연 후에는 마스터가 바뀌므로 현재 마스터를 조회해서 비운다
> for n in $(docker exec redis-7003 redis-cli -p 7003 cluster nodes | awk '$3 ~ /master/ && $3 !~ /fail/ {split($2,a,"[:@]"); print a[2]}'); do
>   docker exec redis-$n redis-cli -p $n flushall
> done
> ```

#### 클러스터로 검증할 때 (local 프로파일)

클러스터 노드는 자기 주소를 도커 내부 주소(`172.18.0.x`)로 알려줍니다. 도커 밖(macOS)에서 도는 앱은 그 주소에 닿지 못하므로,
local 프로파일의 `app.redis.nat-map`이 그 주소를 `localhost`의 같은 포트로 바꿔 접속합니다(Lettuce·Redisson 공통).

```bash
./gradlew bootRun --args='--spring.profiles.active=local'
# E2E 스크립트도 클러스터를 보도록 지정 (-c: 다른 노드로의 리다이렉트를 따라감)
REDIS_C=redis-7001 REDIS_ARGS="-c -p 7001" ./scripts/e2e-verify.sh
```

### 0-3. 편의 변수

```bash
export B=http://localhost:8080
export U=901            # 테스트용 사용자 ID (아무 숫자나)
```

---

## 1. API 문서 (Swagger)

| 용도 | 주소 |
|---|---|
| **Swagger UI** (브라우저에서 직접 호출) | http://localhost:8080/swagger-ui/index.html |
| OpenAPI JSON (스펙 원문) | http://localhost:8080/api-docs |
| Kafka UI (토픽·메시지 확인) | http://localhost:8082 |

Swagger UI에서 각 API의 **Try it out** 버튼으로 바로 호출할 수 있습니다. 아래 시나리오는 `curl` 기준으로 적었지만, 전부 Swagger UI로도 동일하게 실행 가능합니다.

Swagger는 8개 그룹으로 나뉩니다:

| 그룹 | 내용 |
|---|---|
| 상품 관리 / 잔액 관리 / 주문 관리 / 쿠폰 관리 | 핵심 비즈니스 API |
| **쿠폰 발급 (비동기)** | Redis + Kafka 기반 대용량 선착순 발급 |
| **상품 랭킹** | Redis Sorted Set 실시간 랭킹 |
| **Redis 모니터링** / **캐시·락 모니터링** | 검증·디버깅용. 운영 노출 비권장 |

### 엔드포인트 지도

| 도메인 | 메서드 | 경로 | 비고 |
|---|---|---|---|
| 잔액 | GET | `/api/v1/users/{userId}/balance` | 부수효과 없음 |
| 잔액 | POST | `/api/v1/users/{userId}/balance/charge` | **분산락** + 잔액·이력 트랜잭션 |
| 잔액 | GET | `/api/v1/users/{userId}/balance/history` | |
| 상품 | GET | `/api/v1/products` | 목록 (캐시 미사용) |
| 상품 | GET | `/api/v1/products/{id}` | **캐시** (`products::{id}`) |
| 쿠폰 | GET | `/api/v1/coupons/available` | |
| 쿠폰 | POST | `/api/v1/coupons/{couponId}/issue` | **동기 발급** (분산락 + DB) |
| 쿠폰 | GET | `/api/v1/coupons/users/{userId}` | 보유 쿠폰 |
| 쿠폰(비동기) | POST | `/api/v1/coupons/async/{couponId}/initialize-stock` | Redis 재고 적재 |
| 쿠폰(비동기) | POST | `/api/v1/coupons/async/issue` | **Redis + Kafka** |
| 쿠폰(비동기) | GET | `/api/v1/coupons/async/status/{requestId}` | 상태 폴링 |
| 쿠폰(비동기) | GET | `/api/v1/coupons/async/{couponId}/stock` | Redis 재고 조회 |
| 주문 | POST | `/api/v1/orders` | **분산락 + 트랜잭션 + AFTER_COMMIT 이벤트** |
| 주문 | GET | `/api/v1/orders/users/{userId}` | |
| 랭킹 | GET | `/api/v1/ranking/products/daily` | Redis ZSet |
| 랭킹 | GET | `/api/v1/ranking/products/weekly` | 3일 집계 (ZUNIONSTORE) |
| 랭킹 | GET | `/api/v1/ranking/products/{productId}/rank` | 1부터 시작하는 등수 |
| 랭킹 | DELETE | `/api/v1/ranking/admin/clear?date=yyyy-MM-dd` | 랭킹 초기화 (관리자) |
| 모니터링 | GET | `/api/monitoring/redis/stats` | 키 패턴별 개수 |
| 모니터링 | GET | `/api/monitoring/redis/locks` | 활성 분산락 |
| 모니터링 | GET | `/api/monitoring/redis/status` | Redis 연결, 상품 캐시 키 수, 활성 락 수 (SCAN) |
| 모니터링 | GET | `/api/monitoring/locks/status` | 활성 분산락 (SCAN) |

### 시드 데이터 (앱 기동 시 생성)

**쿠폰** — id 1~5 발급 가능, **id 6은 만료됨**(실패 케이스 테스트용). 쿠폰마다 발급 방식이 정해져 있고, 다른 경로로 요청하면 `COUPON_ISSUE_TYPE_MISMATCH`(400)

| id | 이름 | 수량 | 할인 | 발급 방식 |
|---|---|---|---|---|
| 1 | 선착순 5,000원 할인 (비동기) | 100 | 5,000원 | **ASYNC** (`/api/v1/coupons/async/issue`) |
| 2 | 선착순 VIP 10% 할인 (비동기) | 50 | 10% | **ASYNC** |
| 3 | 선착순 20% 할인 | 10 | 20% (소량 → 경합 테스트용) | SYNC (`/api/v1/coupons/{id}/issue`) |
| 4 | 첫 주문 15% 할인 | 200 | 15% | SYNC |
| 5 | 고액 주문 10만원 할인 | 30 | 10만원 (최소주문 100만원) | SYNC |

**상품** — id 1~10. 검증에 쓰기 좋은 것:

| id | 이름 | 가격 | 재고 |
|---|---|---|---|
| 1 | 고성능 노트북 | 1,500,000 | 10 |
| 2 | 무선 마우스 | 50,000 | 50 |
| 9 | 마우스패드 | 25,000 | 100 |

---

## 2. 유스케이스별 동작 확인

### UC-1. 잔액 충전 (분산락 + 트랜잭션 경계)

```bash
# 1) 신규 사용자 조회 — 행을 만들지 않고 0원을 반환해야 함
curl -s "$B/api/v1/users/$U/balance" | jq
# 기대: {"userId":901,"balance":0,"lastUpdated":null}

# 2) 충전 (1회 최대 100만원)
curl -s -X POST "$B/api/v1/users/$U/balance/charge" \
  -H 'Content-Type: application/json' -d '{"amount":1000000}' | jq

# 3) 이력 — 충전과 이력이 함께 저장됐는지
curl -s "$B/api/v1/users/$U/balance/history" | jq
```

**확인 포인트**
- 응답의 `previousBalance` → `currentBalance` 증가
- 이력에 `CHARGE`가 남고 `balanceAfter`가 충전 후 잔액과 일치
- 앱 로그에 락 획득/해제가 찍힘:
  ```
  분산락 획득 성공: [ecommerce:user:901]
  분산락 해제 성공: [ecommerce:user:901]
  ```

**실패 케이스**
```bash
curl -s -X POST "$B/api/v1/users/$U/balance/charge" -H 'Content-Type: application/json' \
  -d '{"amount":3000000}' | jq   # → VALIDATION_ERROR (최대 100만원)
curl -s -X POST "$B/api/v1/users/$U/balance/charge" -H 'Content-Type: application/json' \
  -d '{"amount":500}' | jq       # → 최소 충전 금액 미달
```

---

### UC-2. 상품 조회 캐시

```bash
# 1) 캐시 비우고 시작
docker exec redis-loadtest redis-cli del 'products::2'

# 2) 첫 조회 (캐시 미스 → DB 조회 → 캐시 적재)
curl -s "$B/api/v1/products/2" | jq

# 3) Redis에 캐시가 생겼는지
docker exec redis-loadtest redis-cli get 'products::2'

# 4) 두 번째 조회 (캐시 히트) — 앱 로그에 SQL이 안 찍히면 히트
curl -s "$B/api/v1/products/2" > /dev/null
```

**확인 포인트**
- 3번에서 JSON이 나옴. 앞에 `["kr.hhplus.be.server.product.domain.Product", {...}]` 형태로 **타입 정보가 붙어 있음**
  (`Jackson2JsonRedisSerializer` + defaultTyping 때문. 패키지를 옮기면 기존 캐시가 깨지는 구조라는 점을 알아두세요)
- 주문으로 재고가 바뀌면 이 캐시가 무효화됩니다 (UC-4에서 확인)

---

### UC-3. 쿠폰 발급 — 동기 경로

```bash
curl -s -X POST "$B/api/v1/coupons/4/issue" \
  -H 'Content-Type: application/json' -d "{\"userId\":$U}" | jq
```

**확인 포인트**
- 응답에 `userCouponId`가 즉시 담김 = **이 순간 DB 저장 완료**
- 앱 로그: `분산락 획득 성공: ecommerce:coupon:issue:4` (키가 **쿠폰 ID 기준**. 재고를 쿠폰 단위로 경쟁하므로)
- DB 확인:
  ```bash
  docker exec ecommerce-spring-boot-mysql-1 mysql -uapplication -papplication homeplus \
    --default-character-set=utf8mb4 \
    -e "SELECT id,user_id,coupon_id,status FROM user_coupons;"
  ```

**중복 발급 거절**
```bash
curl -s -X POST "$B/api/v1/coupons/4/issue" \
  -H 'Content-Type: application/json' -d "{\"userId\":$U}" | jq
# → COUPON_ALREADY_ISSUED
```

**만료 쿠폰 (id 6)**
```bash
curl -s -X POST "$B/api/v1/coupons/6/issue" \
  -H 'Content-Type: application/json' -d "{\"userId\":$U}" | jq
# → COUPON_EXPIRED
```

---

### UC-4. 주문 생성 (가장 복잡한 경로)

잔액 차감 + 재고 차감 + 쿠폰 사용 + 주문 저장이 **하나의 트랜잭션**이고, 커밋 후 랭킹 집계와 Kafka 전송이 일어납니다.

```bash
# 준비: 잔액 충전 + 쿠폰 발급
curl -s -X POST "$B/api/v1/users/$U/balance/charge" -H 'Content-Type: application/json' -d '{"amount":1000000}' > /dev/null
curl -s -X POST "$B/api/v1/coupons/4/issue" -H 'Content-Type: application/json' -d "{\"userId\":$U}" > /dev/null

# 주문 전 상태 기록
curl -s "$B/api/v1/users/$U/balance" | jq -r '.data.balance'
curl -s "$B/api/v1/products/2" | jq -r '.data.stockQuantity'

# 주문 (마우스 5만원 × 3개 = 15만원, 15% 할인)
curl -s -X POST "$B/api/v1/orders" -H 'Content-Type: application/json' \
  -d "{\"userId\":$U,\"items\":[{\"productId\":2,\"quantity\":3}],\"couponId\":4}" | jq
```

**확인 포인트 — 4개 쓰기가 모두 반영됐는가**

```bash
curl -s "$B/api/v1/users/$U/balance" | jq -r '.data.balance'        # 127,500 차감
curl -s "$B/api/v1/products/2" | jq -r '.data.stockQuantity'         # 3 감소
docker exec ecommerce-spring-boot-mysql-1 mysql -uapplication -papplication homeplus -N \
  -e "SELECT status FROM user_coupons WHERE user_id=$U;"              # USED
docker exec ecommerce-spring-boot-mysql-1 mysql -uapplication -papplication homeplus -N \
  -e "SELECT transaction_type,amount FROM balance_histories WHERE user_id=$U;"  # PAYMENT 추가
```

**락 키 확인** — 앱 로그에서:
```
분산락 획득 성공: [ecommerce:product:2]
```
사용자 ID가 아니라 **주문 대상 상품 ID 기준**입니다. 여러 사용자가 같은 상품 재고를 경쟁하므로 사용자별 락으로는 재고를 못 지킵니다. 상품이 여러 개면 **상품마다 락을 하나씩, 정렬한 순서로 모두** 잡습니다 (`[ecommerce:product:2, ecommerce:product:9]`). 정렬은 두 주문이 서로 반대 순서로 락을 잡아 영원히 기다리는 데드락을 막기 위해서입니다.

> 과거에는 상품 목록 전체를 키 하나(`ecommerce:order:products:2,9`)로 만들어서, 상품 9를 함께 사는 주문이라도 목록이 다르면 서로 막지 못했습니다(판매 40개 중 18개 차감 분실). 지금은 재고 차감 자체도 `UPDATE ... WHERE stock >= ?` 원자적 쿼리라, 락이 잘못돼도 재고가 틀어지지 않습니다. 확인 방법은 6-3을 보세요.

**롤백 검증 (중요)**
```bash
# 재고보다 많이 주문 → 실패해야 하고, 잔액/재고는 그대로여야 함
curl -s -X POST "$B/api/v1/orders" -H 'Content-Type: application/json' \
  -d "{\"userId\":$U,\"items\":[{\"productId\":2,\"quantity\":9999}]}" | jq
# → INSUFFICIENT_STOCK

# 잔액·재고 변동 없음을 확인
curl -s "$B/api/v1/users/$U/balance" | jq -r '.data.balance'
curl -s "$B/api/v1/products/2" | jq -r '.data.stockQuantity'
```

**AFTER_COMMIT 이벤트 확인** → 3장에서 상세히 다룹니다.

---

### UC-5. 쿠폰 발급 — 비동기 경로 (Redis + Kafka)

3장에서 requestId로 전 구간을 추적합니다. 여기서는 실행만:

```bash
# 1) Redis에 재고 적재 (필수 — 안 하면 Redis에 재고 키가 없음)
curl -s -X POST "$B/api/v1/coupons/async/1/initialize-stock" | jq

# 2) 재고 확인
curl -s "$B/api/v1/coupons/async/1/stock" | jq

# 3) 발급 요청 → requestId 받기
curl -s -X POST "$B/api/v1/coupons/async/issue" \
  -H 'Content-Type: application/json' -d '{"userId":902,"couponId":1}' | jq
```

응답이 **즉시** 옵니다:
```json
{ "requestId": "3fc5e3b6-...", "status": "PENDING", "issuedCouponId": null }
```

동기 경로와의 차이: 동기는 응답 시점에 발급이 **끝났고**, 비동기는 **접수만** 됐습니다.

---

## 3. Redis에서 확인하는 방법

### 3-1. 키 지도

앱이 Redis를 4가지 용도로 씁니다. 용도별로 키 형식이 다릅니다.

| 용도 | 키 형식 | 자료구조 | 만든 주체 |
|---|---|---|---|
| **분산락** | `ecommerce:coupon:issue:{couponId}`<br>`ecommerce:user:{userId}` (충전·주문)<br>`ecommerce:product:{productId}` (주문, 상품마다) | Hash (Redisson 내부) | Redisson |
| **캐시** | `products::{id}` | String (JSON) | Spring Cache |
| **쿠폰 재고/중복** | `coupon:stock:{couponId}`<br>`coupon:issued:{couponId}`<br>`coupon:request:{requestId}` | String / Set / String | `RedisCouponService` |
| **랭킹** | `ranking:{product}:daily:{yyyy-MM-dd}`<br>`ranking:{product}:3days:...` | Sorted Set | `ProductRankingService` |

### 3-2. 모니터링 API로 한눈에 보기

`redis-cli` 없이 브라우저/curl로도 Redis 상태를 볼 수 있습니다. (Swagger의 **Redis 모니터링**, **캐시/락 모니터링** 그룹)

```bash
# 키 패턴별 개수 — 어떤 기능이 Redis를 쓰고 있는지 한눈에
curl -s "$B/api/monitoring/redis/stats" | jq

# 활성 분산락 (락은 수백 ms만 유지되므로 동시 요청 중에 호출해야 잡힘)
curl -s "$B/api/monitoring/redis/locks" | jq

# Redis 연결 + 상품 캐시 키 수 + 활성 락 수 (SCAN)
curl -s "$B/api/monitoring/redis/status" | jq
```

> `/api/monitoring/redis/stats|locks|cache`는 `KEYS`(O(N), 전체 순회)를,
> `/api/monitoring/redis/status`, `/api/monitoring/locks/status`는 `SCAN`을 사용합니다. 키가 많을 때는 후자를 쓰세요.
> 과거의 캐시 히트율 API(`/cache/metrics`, `/performance/summary`)는 기록하는 코드가 없어 항상 비어 있어서 제거했습니다.

### 3-3. 기본 명령

```bash
# 전체 키 훑어보기 (로컬 검증용. 운영에서는 KEYS 금지 — O(N))
docker exec redis-loadtest redis-cli keys '*'

# 용도별로 좁혀서 보기
docker exec redis-loadtest redis-cli keys 'coupon:*'
docker exec redis-loadtest redis-cli keys 'products*'
docker exec redis-loadtest redis-cli keys 'ranking:*'
docker exec redis-loadtest redis-cli keys 'ecommerce:*'    # 락 (평소엔 비어 있음)

# 타입 확인 후 알맞은 명령으로 읽기
docker exec redis-loadtest redis-cli type coupon:issued:1   # → set
```

### 3-4. 쿠폰 재고/중복 방지 관찰

```bash
# 재고 (String) — 비동기 발급마다 DECR로 1 감소
docker exec redis-loadtest redis-cli get coupon:stock:1

# 발급받은 사용자 (Set) — 중복 방지용
docker exec redis-loadtest redis-cli smembers coupon:issued:1
docker exec redis-loadtest redis-cli sismember coupon:issued:1 902    # 1이면 발급받음

# TTL 확인 (30일)
docker exec redis-loadtest redis-cli ttl coupon:stock:1
```

**실시간으로 보기** — 터미널을 하나 더 열어 모니터를 걸고 API를 호출하면 명령이 흐르는 게 보입니다:

```bash
docker exec redis-loadtest redis-cli monitor
```

비동기 발급 1건을 호출하면 이런 순서가 보입니다:
```
"SISMEMBER" "coupon:issued:1" "902"     ← 중복 확인
"GET" "coupon:stock:1"                   ← 재고 확인
"DECR" "coupon:stock:1"                  ← 재고 확보 (원자적)
"SADD" "coupon:issued:1" "902"           ← 발급 기록
"SET" "coupon:request:{uuid}" "{...}"    ← PENDING 상태 저장
```

> **`DECR`이 핵심입니다.** 100명이 동시에 호출해도 Redis가 한 줄로 세워 100, 99, 98…을 각자에게 돌려주므로,
> 음수를 받은 사람만 탈락합니다. **락이 필요 없는 이유**가 이것입니다.

### 3-5. 분산락 관찰

락은 짧게 잡히고 풀리므로 `keys`로는 잡기 어렵습니다. `monitor`를 켜둔 상태에서 동기 발급을 호출하면:

```bash
docker exec redis-loadtest redis-cli monitor | grep -i ecommerce
```

Redisson은 Lua 스크립트(`EVAL`)로 락을 잡기 때문에 `SET`이 아니라 `EVAL`로 보입니다. 앱 로그가 더 읽기 쉽습니다:
```
분산락 획득 성공: ecommerce:coupon:issue:4
분산락 해제 완료: ecommerce:coupon:issue:4
```

### 3-6. 랭킹(ZSet) 관찰

```bash
TODAY=$(date +%F)
docker exec redis-loadtest redis-cli zrange "ranking:{product}:daily:$TODAY" 0 -1 WITHSCORES
# 예: 1) "2"  2) "3"      ← 상품 2가 3개 팔림

docker exec redis-loadtest redis-cli ttl "ranking:{product}:daily:$TODAY"

# API로도 확인
curl -s "$B/api/v1/ranking/products/daily" | jq
```

주문을 하면 **커밋 후에** 이 점수가 올라갑니다. 주문이 실패하면 올라가지 않아야 합니다 (`AFTER_COMMIT` 검증).

### 3-7. 캐시 무효화 관찰

```bash
# 캐시 적재
curl -s "$B/api/v1/products/9" > /dev/null
docker exec redis-loadtest redis-cli get 'products::9'   # 값 있음

# 주문으로 재고 변경
curl -s -X POST "$B/api/v1/orders" -H 'Content-Type: application/json' \
  -d "{\"userId\":$U,\"items\":[{\"productId\":9,\"quantity\":1}]}" > /dev/null

# 캐시가 지워졌는지 (또는 새 재고로 갱신됐는지)
docker exec redis-loadtest redis-cli get 'products::9'
curl -s "$B/api/v1/products/9" | jq -r '.data.stockQuantity'
```

---

## 4. requestId로 Kafka 전 구간 추적

비동기 쿠폰 발급 1건이 **Redis → Kafka → Consumer → DB → Redis(상태)** 로 흐르는 걸 끝까지 따라갑니다.

### 4-1. 발급 요청하고 requestId 확보

```bash
# 재고 적재 (한 번만)
curl -s -X POST "$B/api/v1/coupons/async/1/initialize-stock" > /dev/null

# 발급 요청
RESP=$(curl -s -X POST "$B/api/v1/coupons/async/issue" \
  -H 'Content-Type: application/json' -d '{"userId":903,"couponId":1}')
echo "$RESP" | jq

RID=$(echo "$RESP" | jq -r '.data.requestId')
echo "requestId = $RID"
```

### 4-2. 1단계 — Redis에서 판정이 끝났는지

```bash
docker exec redis-loadtest redis-cli get coupon:stock:1              # 1 감소
docker exec redis-loadtest redis-cli sismember coupon:issued:1 903   # → 1
docker exec redis-loadtest redis-cli get "coupon:request:$RID"       # → PENDING JSON
```

**이 시점에 선착순 승패는 이미 결정됐습니다.** DB는 아직 아무것도 모릅니다.

### 4-3. 2단계 — Kafka에 메시지가 들어갔는지

```bash
# 토픽 상태 (파티션 3개)
docker exec kafka kafka-topics --bootstrap-server kafka:29092 --describe --topic coupon-issue

# 파티션별 마지막 오프셋 = 메시지가 실제로 들어왔는지 가장 빠르게 확인하는 방법
docker exec kafka kafka-get-offsets --bootstrap-server kafka:29092 --topic coupon-issue
#   coupon-issue:0:0   ← 파티션0 비어있음
#   coupon-issue:1:0
#   coupon-issue:2:2   ← 파티션2에 2건

# 메시지 실제 내용 보기 (처음부터 전부)
docker exec kafka kafka-console-consumer --bootstrap-server kafka:29092 \
  --topic coupon-issue --from-beginning --timeout-ms 8000 \
  --formatter-property print.key=true --formatter-property key.separator=' | '
```

출력 예시 — **키가 `user:{userId}`** 이고 값이 이벤트 JSON입니다 (토픽에 이전 실행의 `coupon:{couponId}` 키 메시지가 남아 있을 수 있습니다):
```
user:903 | {"eventId":"...","couponId":1,"userId":903,"requestId":"3fc5e3b6-...","issuedAt":[2026,8,11,...]}
```

> **주의 2가지**
> - `--property`(deprecated)를 쓰면 출력이 나오지 않습니다. **`--formatter-property`** 를 쓰세요.
> - `--timeout-ms`는 **8000 이상**을 주세요. 3000이면 컨슈머 리밸런스가 끝나기 전에 종료돼 빈 결과가 나옵니다.
> - 마지막에 `TimeoutException`이 찍히는 것은 **정상**입니다 (지정 시간 후 종료하는 방식).

> **키가 쿠폰 ID인 이유**: 같은 키는 항상 같은 파티션으로 가고, 파티션 안에서는 순서가 보장됩니다.
> 즉 **같은 쿠폰의 발급 순서가 보장**됩니다 (선착순의 근거).

**내 requestId만 찾기**:
```bash
docker exec kafka kafka-console-consumer --bootstrap-server kafka:29092 \
  --topic coupon-issue --from-beginning --timeout-ms 8000 2>/dev/null | grep "$RID"
```

### 4-4. 3단계 — Consumer가 처리했는지 (LAG)

```bash
docker exec kafka kafka-consumer-groups --bootstrap-server kafka:29092 \
  --describe --group coupon-issue-consumer-group
```

```
GROUP                        TOPIC         PARTITION CURRENT-OFFSET LOG-END-OFFSET LAG
coupon-issue-consumer-group  coupon-issue  0         -              0              -
coupon-issue-consumer-group  coupon-issue  1         -              0              -
coupon-issue-consumer-group  coupon-issue  2         1              1              0
```

읽는 법:
- **`LAG = 0`** → 밀린 메시지 없음 = 처리 완료
- `LAG`이 계속 쌓이면 Consumer가 못 따라가는 상태 (부하 테스트에서 볼 지점)
- **CONSUMER-ID가 3개** = `concurrency: 3`이 실제로 동작 중. 파티션이 3개라 1:1로 배정됩니다
  - 파티션이 1개면 컨슈머 1개만 일하고 2개는 놉니다. 그래서 `KafkaTopicConfig`에서 파티션을 3개로 명시합니다
- 처리 직후에는 `LAG`이 1~3 정도 남아 보일 수 있습니다. `enable.auto.commit`이 1초 주기로 오프셋을 커밋하기 때문이며, 몇 초 뒤 다시 보면 0이 됩니다
- `CURRENT-OFFSET`이 `-`인 파티션은 "이 그룹이 아직 한 번도 커밋하지 않음"입니다. 메시지가 그 파티션에 오지 않았다면 정상입니다

**파티션 배정에 대해 알아둘 점**
- `coupon-issue`의 메시지 키는 `user:{userId}`입니다. 과거에는 `coupon:{couponId}`라 같은 쿠폰이 **항상 같은 파티션**으로 가서, 선착순 이벤트에서 **컨슈머 3개 중 1개만 일했습니다** (핫 키, 실측 30건 → 파티션 하나). 선착순은 Redis에서 이미 결정돼 쿠폰별 순서가 필요 없어 사용자 기준으로 바꿨습니다. 처리량 변화는 부하 테스트에서 확인할 지점입니다
- `order-completed`는 키가 `null`입니다. null 키는 라운드로빈이 아니라 **Sticky 파티셔너**(배치가 찰 때까지 한 파티션)라서, 수동 검증처럼 트래픽이 적으면 모든 메시지가 한 파티션에 쌓입니다. 고장이 아닙니다

앱 로그에서도 확인:
```
📥 쿠폰 발급 이벤트 수신: eventId=..., couponId=1, userId=903, partition=2, offset=1
✅ 쿠폰 발급 완료: userCouponId=..., couponId=1, userId=903
```

### 4-5. 4단계 — DB에 저장됐는지

```bash
docker exec ecommerce-spring-boot-mysql-1 mysql -uapplication -papplication homeplus \
  --default-character-set=utf8mb4 \
  -e "SELECT id,user_id,coupon_id,status FROM user_coupons WHERE user_id=903;"
```

### 4-6. 5단계 — 상태가 COMPLETED로 바뀌었는지

```bash
curl -s "$B/api/v1/coupons/async/status/$RID" | jq
```

```json
{
  "requestId": "3fc5e3b6-...",
  "status": "COMPLETED",
  "requestedAt": "2026-08-11T16:29:34.504",
  "completedAt": "2026-08-11T16:29:34.969",
  "issuedCouponId": 1
}
```

`requestedAt`과 `completedAt` 차이가 **요청부터 DB 반영까지 걸린 시간**입니다 (검증 시 약 465ms).

Redis 원본도 확인:
```bash
docker exec redis-loadtest redis-cli get "coupon:request:$RID"
```

### 4-7. 전 구간 요약

```
POST /api/v1/coupons/async/issue
  │
  ├─[Redis] SISMEMBER coupon:issued:1  → 중복 아님
  ├─[Redis] DECR coupon:stock:1        → 재고 확보 (선착순 판정 완료)
  ├─[Redis] SADD coupon:issued:1 903
  ├─[Redis] SET coupon:request:{RID} PENDING
  ├─[Kafka] 발행 → topic=coupon-issue, key=couponId, partition=hash(key)
  └─ 즉시 응답 { requestId, PENDING }
        ⋮  (별도 스레드)
  CouponIssueConsumer  @KafkaListener + @Transactional (concurrency=3)
  ├─ 멱등성 체크 (user_coupons 조회)
  ├─[MySQL] INSERT user_coupons
  └─[Redis] SET coupon:request:{RID} COMPLETED   ← 이게 없으면 폴링이 영원히 PENDING
```

### 4-8. Kafka UI로 보기 (브라우저)

http://localhost:8082 에서 클릭으로 확인할 수 있습니다:

- **Topics** → `coupon-issue` → **Messages**: 메시지 키·값·파티션·오프셋·헤더
  - 헤더에 `eventId`, `eventType`, `aggregateId`, `occurredOn`이 담겨 있습니다
- **Consumers** → `coupon-issue-consumer-group`: 파티션 배정과 LAG
- `order-completed` 토픽도 같은 방식으로 확인 (주문 완료 시 발행)

---

## 5. 주문 → AFTER_COMMIT 이벤트 추적

주문은 **커밋 후에** 랭킹 집계와 데이터 플랫폼 전송이 일어납니다.

```bash
TODAY=$(date +%F)

# 랭킹 멤버는 JSON 직렬화돼 따옴표가 포함된 문자열("9")로 저장된다 → '"9"'로 조회해야 한다 (9로 조회하면 항상 nil)
# 주문 전
docker exec redis-loadtest redis-cli zscore "ranking:{product}:daily:$TODAY" '"9"'
docker exec kafka kafka-consumer-groups --bootstrap-server kafka:29092 \
  --describe --group data-platform-consumer-group | grep order-completed

# 주문
curl -s -X POST "$B/api/v1/orders" -H 'Content-Type: application/json' \
  -d "{\"userId\":$U,\"items\":[{\"productId\":9,\"quantity\":2}]}" | jq -r '.data.orderNumber'

# 주문 후 — 랭킹 점수 +2, order-completed 오프셋 +1
docker exec redis-loadtest redis-cli zscore "ranking:{product}:daily:$TODAY" '"9"'
docker exec kafka kafka-console-consumer --bootstrap-server kafka:29092 \
  --topic order-completed --from-beginning --timeout-ms 8000
```

**실패 시엔 이벤트가 나가지 않아야 합니다** (핵심 검증):
```bash
# 재고 초과로 실패시키고
curl -s -X POST "$B/api/v1/orders" -H 'Content-Type: application/json' \
  -d "{\"userId\":$U,\"items\":[{\"productId\":9,\"quantity\":9999}]}" > /dev/null

# 랭킹 점수와 오프셋이 그대로인지 확인 → 그대로여야 정상
docker exec redis-loadtest redis-cli zscore "ranking:{product}:daily:$TODAY" '"9"'
```

트랜잭션 안에서 바로 발행했다면 "주문 완료" 이벤트만 나가고 주문은 없는 **유령 이벤트**가 생깁니다. `@TransactionalEventListener(AFTER_COMMIT)`이 이걸 막습니다.

---

## 6. 동시성 직접 확인하기

### 6-1. 선착순 쿠폰 — 동기 vs 비동기

```bash
# 동기: 쿠폰 3번(재고 10개)에 30명이 동시 발급 시도
seq 1000 1029 | xargs -P 30 -I{} curl -s -o /dev/null -w '%{http_code} ' \
  -X POST "$B/api/v1/coupons/3/issue" -H 'Content-Type: application/json' -d '{"userId":{}}'
echo

# 정확히 10명만 성공했는지 (초과 발급 0건)
docker exec ecommerce-spring-boot-mysql-1 mysql -uapplication -papplication homeplus -N \
  -e "SELECT COUNT(*) FROM user_coupons WHERE coupon_id=3;"
# → 10
```

```bash
# 비동기: Redis 재고를 10으로 맞추고 30명 동시 요청
docker exec redis-loadtest redis-cli set coupon:stock:2 10
seq 2000 2029 | xargs -P 30 -I{} curl -s -o /dev/null -w '%{http_code} ' \
  -X POST "$B/api/v1/coupons/async/issue" -H 'Content-Type: application/json' \
  -d '{"userId":{},"couponId":2}'
echo
docker exec redis-loadtest redis-cli get coupon:stock:2     # → 0 (음수 아님)
docker exec redis-loadtest redis-cli scard coupon:issued:2  # → 10
```

두 경로의 **응답 시간 차이**를 체감해 보세요. 동기는 락 대기가 있고, 비동기는 Redis 연산만 합니다.

### 6-2. 주문 재고 정합성

```bash
# 상품 1(재고 10개)에 여러 사용자가 동시 주문
# 노트북 3대 = 450만원, 1회 충전 한도는 100만원 → 사용자당 5번 충전
for u in 3001 3002 3003 3004 3005; do
  for _ in 1 2 3 4 5; do
    curl -s -X POST "$B/api/v1/users/$u/balance/charge" \
      -H 'Content-Type: application/json' -d '{"amount":1000000}' > /dev/null
  done
done

seq 3001 3005 | xargs -P 5 -I{} curl -s -o /dev/null -w '%{http_code} ' \
  -X POST "$B/api/v1/orders" -H 'Content-Type: application/json' \
  -d '{"userId":{},"items":[{"productId":1,"quantity":3}]}'
echo

# 재고가 음수가 아니고, 성공 건수 × 3 만큼만 줄었는지
curl -s "$B/api/v1/products/1" | jq -r '.data.stockQuantity'
```

### 6-3. 상품 구성이 다른 주문이 같은 상품을 살 때

6-2처럼 모두 같은 상품 목록이면 락 키가 같아서 문제가 드러나지 않습니다. **목록이 다르지만 상품이 겹치는** 경우가 진짜 시험대입니다.

```bash
# 상품 9를 [9]로 사는 주문 20건 + [8,9]로 사는 주문 20건을 동시에
for u in $(seq 7001 7040); do
  curl -s -o /dev/null -X POST "$B/api/v1/users/$u/balance/charge" \
    -H 'Content-Type: application/json' -d '{"amount":1000000}'
done

S9=$(curl -s "$B/api/v1/products/9" | jq .data.stockQuantity)
( for u in $(seq 7001 7020); do echo "$u 9"; done
  for u in $(seq 7021 7040); do echo "$u 8,9"; done ) | xargs -P 40 -L1 sh -c '
  if [ "$1" = "9" ]; then body="{\"userId\":$0,\"items\":[{\"productId\":9,\"quantity\":1}]}"
  else body="{\"userId\":$0,\"items\":[{\"productId\":8,\"quantity\":1},{\"productId\":9,\"quantity\":1}]}"; fi
  curl -s -o /dev/null -X POST '"$B"'/api/v1/orders -H "Content-Type: application/json" -d "$body"'

# 판매 수량(order_items 합계)과 재고 감소량이 같아야 함
echo "재고 감소: $((S9 - $(curl -s "$B/api/v1/products/9" | jq .data.stockQuantity)))"
docker exec ecommerce-spring-boot-mysql-1 mysql -uapplication -papplication homeplus -N \
  -e "SELECT SUM(quantity) FROM order_items WHERE product_id=9;"
```

수정 전에는 40개를 팔고 재고가 22개만 줄었습니다. 앱 로그에서 `[8,9]` 주문이 `[ecommerce:product:8, ecommerce:product:9]` 두 락을 함께 잡는 것을 볼 수 있습니다.

### 6-4. 같은 사용자의 동시 주문 (잔액·쿠폰) / 동기·비동기 쿠폰 수량

상품이 서로 다르면 상품 락은 겹치지 않습니다. 이때 같은 사용자의 **잔액**과 **보유 쿠폰**을 지키는 것은 사용자 락(`ecommerce:user:{userId}`)과 원자적 UPDATE입니다.

```bash
U=8801
curl -s -o /dev/null -X POST "$B/api/v1/users/$U/balance/charge" -H 'Content-Type: application/json' -d '{"amount":1000000}'
B0=$(curl -s "$B/api/v1/users/$U/balance" | jq -r .data.balance)

# 서로 다른 상품 5개를 동시에 주문
printf "2\n3\n5\n7\n9\n" | xargs -P 5 -I{} curl -s -o /dev/null -X POST "$B/api/v1/orders" \
  -H 'Content-Type: application/json' -d "{\"userId\":$U,\"items\":[{\"productId\":{},\"quantity\":1}]}"

# 잔액 감소 = 결제 이력 합계여야 함
echo "잔액 감소: $(echo "$B0 - $(curl -s "$B/api/v1/users/$U/balance" | jq -r .data.balance)" | bc)"
docker exec ecommerce-spring-boot-mysql-1 mysql -uapplication -papplication homeplus -N \
  -e "SELECT SUM(amount) FROM balance_histories WHERE user_id=$U AND transaction_type='PAYMENT';"
```

수정 전에는 425,000원을 결제하고 잔액이 120,000원만 줄었습니다. 같은 방식으로 쿠폰 한 장(`"couponId":4`)을 동시 주문 여러 건에 넣으면, 할인은 **한 건에만** 적용되고 나머지는 거절되어야 합니다.

**쿠폰 수량**은 동기·비동기 어느 경로로 발급해도 `issued_quantity`가 실제 발급 행 수와 같아야 합니다.

```bash
docker exec ecommerce-spring-boot-mysql-1 mysql -uapplication -papplication homeplus -e \
  "SELECT id, total_quantity, issued_quantity, (SELECT COUNT(*) FROM user_coupons uc WHERE uc.coupon_id=c.id) AS rows_ FROM coupons c;"
```

수정 전에는 비동기 발급분이 `issued_quantity`에 반영되지 않아(쿠폰 2: 20장 발급, 수량 0) 동기 발급과 Redis 재고 적재가 잔여 수량을 실제보다 많게 봤습니다. 또 `initialize-stock`은 이제 **재고 키가 없을 때만** 적재하므로, 다시 호출해도 운영 중인 재고가 늘어나지 않습니다.

---

## 7. 트러블슈팅

| 증상 | 원인 | 해결 |
|---|---|---|
| `Unable to connect to Redis` | 단일 Redis 미기동 또는 클러스터 프로파일로 실행 | `docker ps`로 `redis-loadtest` 확인, 프로파일이 `loadtest`인지 확인 |
| Kafka CLI `Timed out waiting for a node assignment` | 컨테이너 안에서 `localhost` 사용 | `--bootstrap-server kafka:29092` |
| 상태가 계속 `PENDING` | Consumer 미동작 또는 Kafka 미기동 | `kafka-consumer-groups --describe`로 LAG·컨슈머 확인, 앱 로그에 `📥 수신` 있는지 |
| `존재하지 않는 요청 ID입니다` | Redis를 flush했거나 TTL(24h) 만료 | 새로 발급 요청 |
| 쿠폰 재고 키가 없음 | `initialize-stock` 미호출 | `POST /api/v1/coupons/async/{id}/initialize-stock` |
| DB 한글이 `???` | mysql 클라이언트 charset | `--default-character-set=utf8mb4` 추가 |
| 앱 재시작 후 데이터 사라짐 | `app.db.reset-on-start: true` (Flyway clean → migrate) | 정상 동작. Redis도 함께 `flushall` 권장 |
| 기동 시 `Schema-validation: missing column ...` | 엔티티를 바꿨는데 마이그레이션 스크립트를 추가하지 않음 | `db/migration/V{다음번호}__설명.sql` 추가 |
| `kafka-console-consumer`가 빈 결과 | `--property`(deprecated) 사용 또는 timeout 너무 짧음 | `--formatter-property`, `--timeout-ms 8000` |
| console-consumer 끝에 `TimeoutException` | `--timeout-ms` 만료로 종료 | 정상 동작 |
| 포트 8080 사용 중 | 다른 프로세스 | `lsof -nP -iTCP:8080 -sTCP:LISTEN`으로 확인 후 종료하거나 `--server.port=8081` |
| Swagger에서 CORS 오류 | Swagger UI 포트 ≠ 앱 포트 | 앱을 띄운 포트의 Swagger UI를 여세요 (8080이면 `localhost:8080/swagger-ui/index.html`) |

### 상태 초기화

```bash
docker exec redis-loadtest redis-cli flushall      # Redis 전체 비우기
# 앱 재시작 → DB 초기화 + 시드 재생성
```

---

## 부록. 왜 검증은 단일 Redis로 하는가

`local` 프로파일의 Redis 클러스터(3 마스터 + 3 레플리카)는 **그 자체로는 정상 동작**합니다 — 샤딩, 복제, 페일오버(마스터 중단 시 11초 내 레플리카 승격), 복구 모두 검증됐습니다.

문제는 **호스트에서 실행되는 앱 ↔ 도커 내부 IP** 주소 변환입니다.

```
① 앱 → 127.0.0.1:7001 접속 → "CLUSTER NODES 알려줘"
② 클러스터 응답: "172.18.0.2:7001, 172.18.0.3:7002, ..."   ← 도커 내부 IP
③ 앱 → 172.18.0.3:7002 직접 접속 시도 → 호스트에서 도달 불가 ❌
```

클러스터는 슬롯이 노드별로 나뉘어 있어 클라이언트가 **해당 노드에 직접 붙어야** 하고, 그래서 토폴로지 조회가 필수입니다. 단일 Redis는 이 2단계가 없어 문제가 구조적으로 사라집니다.

현재 `RedissonConfig`에는 NAT 매핑(`172.18.0.2:7001` → `127.0.0.1:7001`)이 하드코딩돼 있어 **분산락은 클러스터에서 동작**하지만, Lettuce(캐시·쿠폰·랭킹)에는 같은 매핑이 없어 **접속에 실패**합니다. 게다가 이 하드코딩된 IP는 컨테이너 기동 순서에 의존하므로 언제든 어긋날 수 있습니다.

클러스터로 검증하려면 셋 중 하나가 필요합니다:
1. 앱도 같은 도커 네트워크에서 실행
2. 컨테이너에 고정 IP 지정 + **양쪽 클라이언트**에 NAT 매핑
3. 호스트 네트워크 모드

부하 테스트에서는 클러스터 리다이렉트가 측정 변수로 섞이기도 하므로, **기능·성능 검증은 단일 Redis, 고가용성 시연은 클러스터**로 나누는 것이 실용적입니다.

### 클러스터 페일오버 시연 (참고)

```bash
docker compose -f docker-compose-local.yml up -d

# 구성 확인 — 마스터 3 + 슬레이브 3, 16384 슬롯
docker exec redis-7001 redis-cli -p 7001 cluster info | grep -E 'cluster_state|slots_assigned'
docker exec redis-7001 redis-cli -p 7001 cluster nodes

# 마스터 중단 → 레플리카 승격 (약 11초)
docker stop redis-7002
docker exec redis-7001 redis-cli -p 7001 cluster nodes    # 7006이 master로

# 복구 → 7002가 슬레이브로 재합류 (역할이 되돌아오지 않음)
docker start redis-7002
docker exec redis-7001 redis-cli -p 7001 cluster nodes
```

---

## Redis 장애 확인 (Phase 1 추가)

loadtest 프로파일(단일 Redis `redis-loadtest`)로 앱을 띄운 상태에서 Redis만 내려 봅니다.

```bash
docker stop redis-loadtest
curl -s -o /dev/null -w "%{http_code} %{time_total}s\n" localhost:8081/api/v1/products/9            # 200 (DB에서 읽음)
curl -s -XPOST localhost:8081/api/v1/orders -H 'Content-Type: application/json' \
  -d '{"userId":1,"items":[{"productId":9,"quantity":1}]}' | jq -r .error.code              # LOCK_ACQUISITION_FAILED (503)
curl -s -XPOST localhost:8081/api/v1/coupons/async/issue -H 'Content-Type: application/json' \
  -d '{"userId":1,"couponId":4}' | jq -r .error.code                                       # SERVICE_UNAVAILABLE (503)
docker start redis-loadtest   # 몇 초 뒤 캐시·주문·쿠폰 모두 정상
```

| API | Redis 장애 중 기대 응답 |
|---|---|
| 상품 조회 | 200 (캐시 없이 DB) |
| 잔액 조회 등 DB만 쓰는 API | 200 |
| 주문·충전·동기 쿠폰 발급 | 503 `LOCK_ACQUISITION_FAILED` (분산락 없이 진행하지 않음) |
| 비동기 쿠폰 요청·랭킹 | 503 `SERVICE_UNAVAILABLE` |

자동 테스트: `RedisOutageIntegrationTest`(Redis 컨테이너 일시정지 → 조회·쓰기·주문·복구 확인)

