#!/bin/bash
# Runs once, when the mysql-data volume is first initialised (official mysql image entrypoint).
# Creates one schema per microservice and gives the application account (MYSQL_USER, created by the image
# from DB_USERNAME/DB_PASSWORD) full rights on the scm_* schemas only: no global, FILE, SUPER or GRANT OPTION.
set -euo pipefail

if [ -z "${MYSQL_USER:-}" ]; then
  echo "01-scm-databases.sh: MYSQL_USER is not set; the services need an application account" >&2
  exit 1
fi

mysql --protocol=socket -uroot -p"${MYSQL_ROOT_PASSWORD}" <<SQL
CREATE DATABASE IF NOT EXISTS scm_user;
CREATE DATABASE IF NOT EXISTS scm_product;
CREATE DATABASE IF NOT EXISTS scm_inventory;
CREATE DATABASE IF NOT EXISTS scm_order;
CREATE DATABASE IF NOT EXISTS scm_procurement;
CREATE DATABASE IF NOT EXISTS scm_warehouse;
CREATE DATABASE IF NOT EXISTS scm_shipment;
CREATE DATABASE IF NOT EXISTS scm_billing;
CREATE DATABASE IF NOT EXISTS scm_notification;
GRANT ALL PRIVILEGES ON \`scm\\_%\`.* TO '${MYSQL_USER}'@'%';
FLUSH PRIVILEGES;
SQL
