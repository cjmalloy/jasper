ARG PG_MAJOR=19
FROM postgres:${PG_MAJOR}
# Set POSTGIS=false for plain PostgreSQL; Jasper enables the extension when it is installed
ARG POSTGIS=true
RUN if [ "$POSTGIS" = "true" ]; then \
      apt-get update \
      && apt-get install -y --no-install-recommends postgresql-$PG_MAJOR-postgis-3 \
      && rm -rf /var/lib/apt/lists/*; \
    fi
