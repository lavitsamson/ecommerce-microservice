#!/bin/bash
# Runs once, when the MySQL data volume is first initialised.
# Creates one database and one user per service; each user can only access its own database.
set -euo pipefail

create_db() {
  local db="$1" user="$2" password="$3"
  echo "Creating database ${db} with user ${user}"
  mysql --protocol=socket -uroot -p"${MYSQL_ROOT_PASSWORD}" <<SQL
CREATE DATABASE IF NOT EXISTS \`${db}\`;
CREATE USER IF NOT EXISTS '${user}'@'%' IDENTIFIED BY '${password}';
GRANT ALL PRIVILEGES ON \`${db}\`.* TO '${user}'@'%';
SQL
}

create_db ecommerce_auth_db      auth_service      "${AUTH_DB_PASSWORD}"
create_db ecommerce_product_db   product_service   "${PRODUCT_DB_PASSWORD}"
create_db ecommerce_inventory_db inventory_service "${INVENTORY_DB_PASSWORD}"
create_db ecommerce_cart_db      cart_service      "${CART_DB_PASSWORD}"
create_db ecommerce_order_db     order_service     "${ORDER_DB_PASSWORD}"

mysql --protocol=socket -uroot -p"${MYSQL_ROOT_PASSWORD}" -e "FLUSH PRIVILEGES;"
