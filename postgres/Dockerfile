FROM postgres:12
RUN mkdir temp
RUN groupadd non-root-postgres-group
RUN useradd non-root-postgres-user --group non-root-postgres-group
RUN chown -R non-root-postgres-user:non-root-postgres-group /temp
RUN chmod 777 /temp
# Create the per-deployment databases on first init (isolates recovery tests from each other)
COPY init-databases.sql /docker-entrypoint-initdb.d/init-databases.sql
USER non-root-postgres
