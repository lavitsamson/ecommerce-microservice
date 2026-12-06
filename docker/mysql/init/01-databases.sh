#!/bin/bash
# Creates one database and one user per service; each user can only access its own database.
# Run by the one-shot "mysql-init" service in docker-compose.yml on every "docker compose up", against
# the running MySQL server. Idempotent, so a service added later gets its database on an existing
# volume too. Existing users keep their password (CREATE USER IF NOT EXISTS).
set -euo pipefail

export MYSQL_PWD="${MYSQL_ROOT_PASSWORD}"   # not on the command line
MYSQL=(mysql --protocol=tcp -h "${MYSQL_HOST:-mysql}" -uroot)

create_db() {
  local db="$1" user="$2" password="$3"
  echo "Database ${db}, user ${user}"
  "${MYSQL[@]}" <<SQL
CREATE DATABASE IF NOT EXISTS \`${db}\`;
CREATE USER IF NOT EXISTS '${user}'@'%' IDENTIFIED BY '${password}';
GRANT ALL PRIVILEGES ON \`${db}\`.* TO '${user}'@'%';
SQL
}

create_db ecommerce_auth_db         auth_service         "${AUTH_DB_PASSWORD}"
create_db ecommerce_product_db      product_service      "${PRODUCT_DB_PASSWORD}"
create_db ecommerce_inventory_db    inventory_service    "${INVENTORY_DB_PASSWORD}"
create_db ecommerce_cart_db         cart_service         "${CART_DB_PASSWORD}"
create_db ecommerce_order_db        order_service        "${ORDER_DB_PASSWORD}"
create_db ecommerce_payment_db      payment_service      "${PAYMENT_DB_PASSWORD}"
create_db ecommerce_notification_db notification_service "${NOTIFICATION_DB_PASSWORD}"

"${MYSQL[@]}" -e "FLUSH PRIVILEGES;"
