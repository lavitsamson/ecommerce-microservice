#!/usr/bin/env bash
# End-to-end smoke test through the API gateway: catalogue, inventory, cart, the order saga
# (including a concurrent oversell attempt), order cancellation, checkout, error responses, access control,
# tracing (one trace per request in Zipkin, across services and Kafka) and the API docs.
#
# Usage:   scripts/e2e-smoke.sh [gateway-url] [zipkin-url]
#          (defaults http://localhost:8080 and http://localhost:9411)
# Needs:   curl, python3 (or python), and the admin account from ADMIN_EMAIL / ADMIN_PASSWORD
#          (taken from the environment, else from ./.env).
# Safe to re-run against the same databases: every run uses its own SKUs and users.
set -uo pipefail

G="${1:-http://localhost:8080}"
Z="${2:-http://localhost:9411}"
J='Content-Type: application/json'
# First interpreter that really runs (on Windows "python3" can be a Microsoft Store stub).
PY=""
for p in python3 python; do "$p" -c 'pass' >/dev/null 2>&1 && { PY=$p; break; }; done
[ -n "$PY" ] || { echo "python3 is required"; exit 2; }
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT

if [ -z "${ADMIN_EMAIL:-}" ] && [ -f .env ]; then
  ADMIN_EMAIL=$(grep -E '^ADMIN_EMAIL=' .env | cut -d= -f2- | tr -d '\r')
  ADMIN_PASSWORD=$(grep -E '^ADMIN_PASSWORD=' .env | cut -d= -f2- | tr -d '\r')
fi
: "${ADMIN_EMAIL:?ADMIN_EMAIL is not set}" "${ADMIN_PASSWORD:?ADMIN_PASSWORD is not set}"

pass=0; fail=0
check() { # name expected actual
  if [ "$2" == "$3" ]; then echo "PASS  $1"; pass=$((pass+1)); else echo "FAIL  $1: expected '$2', got '$3'"; fail=$((fail+1)); fi
}
code() { curl -s -D "$TMP/headers" -o "$TMP/body" -w '%{http_code}' "$@"; }
body() { cat "$TMP/body"; }
header() { grep -i "^$1:" "$TMP/headers" | head -1 | cut -d' ' -f2 | tr -d ''; }
json() { "$PY" -c "import sys,json; d=json.load(sys.stdin); print($1)"; }
login() { curl -s -H "$J" -d "{\"email\":\"$1\",\"password\":\"$2\"}" "$G/api/users/login" | json 'd["token"]'; }

echo "Waiting for the gateway to route requests..."
for _ in $(seq 1 60); do
  [ "$(curl -s -o /dev/null -w '%{http_code}' "$G/api/products")" == 200 ] && break; sleep 2
done

RUN=$RANDOM$RANDOM
PHONE=PHONE-$RUN; CASE=CASE-$RUN; TEMP=TEMP-$RUN
PHONE_LC=$(echo "$PHONE" | tr '[:upper:]' '[:lower:]') # SKUs match without regard to case
A="Authorization: Bearer $(login "$ADMIN_EMAIL" "$ADMIN_PASSWORD")"
for u in alice bob; do
  curl -s -o /dev/null -H "$J" -d "{\"name\":\"$u\",\"email\":\"$u$RUN@example.com\",\"password\":\"Password123\"}" "$G/api/users/register"
done
C="Authorization: Bearer $(login "alice$RUN@example.com" Password123)"
C2="Authorization: Bearer $(login "bob$RUN@example.com" Password123)"

echo "--- products"
check "create product -> 201" 201 "$(code -H "$A" -H "$J" -d "{\"name\":\"Phone\",\"price\":499.99,\"initialStock\":5,\"skuCode\":\"$PHONE\"}" "$G/api/products")"
PHONE_ID=$(body | json 'd["id"]')
check "response has no stock field" False "$(body | json '"stock" in d or "initialStock" in d')"
code -H "$A" -H "$J" -d "{\"name\":\"Case\",\"price\":19.50,\"initialStock\":1,\"skuCode\":\"$CASE\"}" "$G/api/products" >/dev/null
code -H "$A" -H "$J" -d "{\"name\":\"Temp\",\"price\":1.00,\"initialStock\":3,\"skuCode\":\"$TEMP\"}" "$G/api/products" >/dev/null
TEMP_ID=$(body | json 'd["id"]')
check "duplicate SKU -> 409" 409 "$(code -H "$A" -H "$J" -d "{\"name\":\"X\",\"price\":1,\"skuCode\":\"$PHONE\"}" "$G/api/products")"
check "invalid body -> 400" 400 "$(code -H "$A" -H "$J" -d '{"name":"","price":-1,"skuCode":"bad sku!"}' "$G/api/products")"
check "  lists field errors" "['name', 'price', 'skuCode']" "$(body | json 'sorted(d["errors"].keys())')"
check "malformed JSON -> 400" 400 "$(code -H "$A" -H "$J" -d '{nope' "$G/api/products")"
check "customer cannot create -> 403" 403 "$(code -H "$C" -H "$J" -d '{"name":"X","price":1,"skuCode":"X"}' "$G/api/products")"
check "no token -> 401" 401 "$(code "$G/api/cart")"
check "  gateway 401 is a problem" "401 /api/cart" "$(body | json 'd["status"], d["instance"]')"
check "unknown product -> 404" 404 "$(code "$G/api/products/999999999")"
check "  problem+json body" 404 "$(body | json 'd["status"]')"
check "no route -> gateway 404 problem" "404 /api/no-such-route" "$(curl -s "$G/api/no-such-route" | json 'd["status"], d["instance"]')"
check "read product (now cached)" "499.99 [499.99]"   "$(curl -s "$G/api/products/$PHONE_ID" | json 'd["price"]') $(curl -s "$G/api/products/prices?skuCode=$PHONE" | json '[x["price"] for x in d]')"
check "update price -> 200" 200 "$(code -X PUT -H "$A" -H "$J" -d '{"name":"Phone","price":450.00}' "$G/api/products/$PHONE_ID")"
check "  new price at once, by id and by SKU (caches emptied)" "450.0 [450.0]"   "$(curl -s "$G/api/products/$PHONE_ID" | json 'd["price"]') $(curl -s "$G/api/products/prices?skuCode=$PHONE_LC" | json '[x["price"] for x in d]')"
check "product list is paged" "1 True" "$(curl -s "$G/api/products?size=1&sort=price,desc" | json 'len(d["content"]), d["totalElements"] >= 3')"
check "unknown sort field -> 400" 400 "$(code "$G/api/products?sort=description")"

sleep 3 # product-events -> inventory
echo "--- inventory"
check "initial stock from event" 5 "$(curl -s -H "$C" "$G/api/inventory/$PHONE" | json 'd["quantity"]')"
check "batch stock" "[5, 1]" "$(curl -s -H "$C" "$G/api/inventory?skuCode=$PHONE&skuCode=$CASE" | json '[x["quantity"] for x in d]')"
check "batch stock, any case" "[('$PHONE', 5)]" "$(curl -s -H "$C" "$G/api/inventory?skuCode=$PHONE_LC" | json '[(x["skuCode"],x["quantity"]) for x in d]')"
check "unknown SKU -> 404" 404 "$(code -H "$C" "$G/api/inventory/NOPE-$RUN")"
check "customer cannot set stock -> 403" 403 "$(code -X PUT -H "$C" -H "$J" -d '{"quantity":99}' "$G/api/inventory/$CASE")"
check "negative stock -> 400" 400 "$(code -X PUT -H "$A" -H "$J" -d '{"quantity":-1}' "$G/api/inventory/$CASE")"

echo "--- cart"
check "empty cart" "[]" "$(curl -s -H "$C" "$G/api/cart" | json 'd["items"]')"
check "add item -> 200" 200 "$(code -X POST -H "$C" "$G/api/cart/add?skuCode=$PHONE&quantity=1")"
check "same SKU merges" "[('$PHONE', 3)]" "$(curl -s -X POST -H "$C" "$G/api/cart/add?skuCode=$PHONE&quantity=2" | json '[(i["skuCode"],i["quantity"]) for i in d["items"]]')"
check "unknown product -> 404" 404 "$(code -X POST -H "$C" "$G/api/cart/add?skuCode=NOPE-$RUN&quantity=1")"
check "quantity 0 -> 400" 400 "$(code -X POST -H "$C" "$G/api/cart/add?skuCode=$PHONE&quantity=0")"
check "over per-SKU limit -> 400" 400 "$(code -X POST -H "$C" "$G/api/cart/add?skuCode=$PHONE&quantity=98")"
check "remove -> 204" 204 "$(code -X DELETE -H "$C" "$G/api/cart/remove?skuCode=$PHONE")"
check "remove again (idempotent) -> 204" 204 "$(code -X DELETE -H "$C" "$G/api/cart/remove?skuCode=$PHONE")"
check "bulk add merges lines" "[('$PHONE', 2), ('$CASE', 1)]" "$(curl -s -H "$C" -H "$J" -d "{\"items\":[{\"skuCode\":\"$PHONE\",\"quantity\":1},{\"skuCode\":\"$CASE\",\"quantity\":1},{\"skuCode\":\"$PHONE\",\"quantity\":1}]}" "$G/api/cart/items" | json '[(i["skuCode"],i["quantity"]) for i in d["items"]]')"
check "bulk add with unknown SKU -> 404" 404 "$(code -H "$C" -H "$J" -d "{\"items\":[{\"skuCode\":\"$PHONE\",\"quantity\":1},{\"skuCode\":\"NOPE-$RUN\",\"quantity\":1}]}" "$G/api/cart/items")"
check "  cart unchanged (all or nothing)" "[2, 1]" "$(curl -s -H "$C" "$G/api/cart" | json '[i["quantity"] for i in d["items"]]')"
check "lowercase SKU joins the product's line" "[('$PHONE', 3), ('$CASE', 1)]" "$(curl -s -X POST -H "$C" "$G/api/cart/add?skuCode=$PHONE_LC&quantity=1" | json '[(i["skuCode"],i["quantity"]) for i in d["items"]]')"

echo "--- order saga"
check "place order -> 201" 201 "$(code -H "$C" -H "$J" -d "{\"orderLineItemsDtoList\":[{\"skuCode\":\"$PHONE\",\"quantity\":1},{\"skuCode\":\"$PHONE_LC\",\"quantity\":1}]}" "$G/api/order")"
ORDER=$(body | json 'd["orderNumber"]')
TRACE=$(header X-Trace-Id)
check "  starts PENDING" PENDING "$(body | json 'd["status"]')"
check "  response names its trace (X-Trace-Id)" 32 "${#TRACE}"
check "  duplicate lines merged (any case)" "[('$PHONE', 2)]" "$(body | json '[(i["skuCode"],i["quantity"]) for i in d["items"]]')"
check "  total from server price (BigDecimal)" 1 "$(body | grep -c '"totalAmount":900.00')"
sleep 3
check "  becomes CONFIRMED" CONFIRMED "$(curl -s -H "$C" "$G/api/order/$ORDER" | json 'd["status"]')"
check "  stock 5 -> 3" 3 "$(curl -s -H "$C" "$G/api/inventory/$PHONE" | json 'd["quantity"]')"
check "other user cannot see it -> 404" 404 "$(code -H "$C2" "$G/api/order/$ORDER")"
check "quantity > stock -> 409" 409 "$(code -H "$C" -H "$J" -d "{\"orderLineItemsDtoList\":[{\"skuCode\":\"$PHONE\",\"quantity\":4}]}" "$G/api/order")"
check "unknown SKU -> 400" 400 "$(code -H "$C" -H "$J" -d "{\"orderLineItemsDtoList\":[{\"skuCode\":\"NOPE-$RUN\",\"quantity\":1}]}" "$G/api/order")"
check "empty order -> 400" 400 "$(code -H "$C" -H "$J" -d '{"orderLineItemsDtoList":[]}' "$G/api/order")"
check "client price ignored" 1 "$(code -H "$C" -H "$J" -d "{\"orderLineItemsDtoList\":[{\"skuCode\":\"$PHONE\",\"quantity\":1,\"price\":0.01}]}" "$G/api/order" >/dev/null; body | grep -c '"totalAmount":450.00')"

echo "--- oversell race: 5 concurrent orders for 1 unit"
for i in 1 2 3 4 5; do
  curl -s -o /dev/null -w '%{http_code}\n' -H "$C" -H "$J" -d "{\"orderLineItemsDtoList\":[{\"skuCode\":\"$CASE\",\"quantity\":1}]}" "$G/api/order" &
done > "$TMP/race"; wait
echo "      HTTP: $(sort "$TMP/race" | uniq -c | tr -s ' \n' ' ')"
sleep 4
RESULT=$(curl -s -H "$C" "$G/api/order" | json "' '.join(str([o['status'] for o in d if o['items'][0]['skuCode']=='$CASE'].count(s)) for s in ('CONFIRMED','CANCELLED','PENDING'))")
echo "      confirmed / cancelled / pending: $RESULT"
check "  exactly one confirmed, none pending" "1 0" "$(echo "$RESULT" | awk '{print $1, $3}')"
check "  stock never negative" 0 "$(curl -s -H "$C" "$G/api/inventory/$CASE" | json 'd["quantity"]')"
check "admin restock" 10 "$(curl -s -X PUT -H "$A" -H "$J" -d '{"quantity":10}' "$G/api/inventory/$CASE" | json 'd["quantity"]')"

echo "--- cancellation"
check "other user cannot cancel -> 404" 404 "$(code -X POST -H "$C2" "$G/api/order/$ORDER/cancel")"
check "cancel confirmed order -> 200" 200 "$(code -X POST -H "$C" "$G/api/order/$ORDER/cancel")"
check "  CANCELLED by customer" "CANCELLED: Cancelled by customer" "$(body | json 'd["status"] + ": " + d["statusReason"]')"
check "cancel again -> 409" 409 "$(code -X POST -H "$C" "$G/api/order/$ORDER/cancel")"
sleep 3 # order-events -> inventory
check "  reserved stock put back, 2 -> 4" 4 "$(curl -s -H "$C" "$G/api/inventory/$PHONE" | json 'd["quantity"]')"

echo "--- checkout (cart -> order)"
# Alice's cart still holds PHONE x3 and CASE x1; PHONE stock is 4, CASE 10.
check "checkout -> 201" 201 "$(code -X POST -H "$C" "$G/api/order/checkout")"
CHECKOUT=$(body | json 'd["orderNumber"]')
check "  the cart's lines, server prices" "[('$PHONE', 3), ('$CASE', 1)] 1369.5"   "$(body | json 'str([(i["skuCode"],i["quantity"]) for i in d["items"]]) + " " + str(d["totalAmount"])')"
sleep 3 # order-events -> cart-service and inventory-service
check "  cart emptied" "[]" "$(curl -s -H "$C" "$G/api/cart" | json 'd["items"]')"
check "  order CONFIRMED, stock 4 -> 1" "CONFIRMED 1"   "$(curl -s -H "$C" "$G/api/order/$CHECKOUT" | json 'd["status"]') $(curl -s -H "$C" "$G/api/inventory/$PHONE" | json 'd["quantity"]')"
check "empty cart -> 400" 400 "$(code -X POST -H "$C" "$G/api/order/checkout")"

echo "--- delete propagation"
check "delete product -> 204" 204 "$(code -X DELETE -H "$A" "$G/api/products/$TEMP_ID")"
sleep 3
check "inventory row removed" 404 "$(code -H "$C" "$G/api/inventory/$TEMP")"
check "delete again -> 404" 404 "$(code -X DELETE -H "$A" "$G/api/products/$TEMP_ID")"

echo "--- defence in depth: calling services directly, past the gateway"
# From inside the Compose network (the gateway's container), as an attacker who got onto it could.
if [ -n "$(docker compose ps -q api-gateway 2>/dev/null)" ]; then
  direct() { docker compose exec -T api-gateway wget -q -S -O /dev/null "$@" 2>&1 | grep -oE 'HTTP/1.1 [0-9]+' | tail -1 | cut -d' ' -f2; }
  check "forged X-User-Id, no token -> 401" 401 "$(direct --header 'X-User-Id: 1' http://cart-service:8085/api/cart)"
  check "customer token cannot create a product -> 403" 403     "$(direct --header "$C" --header "$J" --post-data '{"name":"X","price":1,"skuCode":"X"}' http://product-service:8082/api/products)"
  check "a valid token works directly" 200 "$(direct --header "$C" http://cart-service:8085/api/cart)"
else
  echo "SKIP  not a Compose stack"
fi

echo "--- observability"
check "gateway metrics not public -> 404" 404 "$(code "$G/actuator/prometheus")"
ZTRACE=$(curl -s "$Z/api/v2/trace/$TRACE")
# cart-service consumes order-events too (it only acts on orders placed from the cart).
check "order trace covers gateway and services" "api-gateway cart-service inventory-service order-service product-service"   "$(echo "$ZTRACE" | json "' '.join(sorted({s['localEndpoint']['serviceName'] for s in d}))")"
check "  and both Kafka hops (via the outbox)" "cart-service inventory-service order-service"   "$(echo "$ZTRACE" | json "' '.join(sorted({s['localEndpoint']['serviceName'] for s in d if s.get('kind') == 'CONSUMER'}))")"

echo "--- API docs"
check "Swagger UI -> 200" 200 "$(code -L "$G/swagger-ui.html")"
check "  lists every service" "auth-service cart-service inventory-service order-service product-service"   "$(curl -s "$G/v3/api-docs/swagger-config" | json "' '.join(sorted(u['name'] for u in d['urls']))")"
DOCS=""; for s in auth-service product-service inventory-service cart-service order-service; do DOCS="$DOCS $(code "$G/api-docs/$s")"; done
check "every service's description, without a token" " 200 200 200 200 200" "$DOCS"
check "  order API has cancel, no gateway header" "True False"   "$(curl -s "$G/api-docs/order-service" | json "str('/api/order/{orderNumber}/cancel' in d['paths']) + ' ' + str('X-User-Id' in json.dumps(d))")"

echo "--- auth"
check "duplicate email -> 409" 409 "$(code -H "$J" -d "{\"name\":\"a\",\"email\":\"alice$RUN@example.com\",\"password\":\"Password123\"}" "$G/api/users/register")"

echo; echo "passed=$pass failed=$fail"
[ "$fail" -eq 0 ]
