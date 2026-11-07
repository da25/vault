from collections.abc import Iterator

from sqlalchemy import create_engine
from sqlalchemy.engine import make_url
from sqlalchemy.orm import Session

from real_debrid_vault.config import get_settings
from real_debrid_vault.logging_config import configure_sql_logging

database_url = make_url(get_settings().database_url.get_secret_value())
# Preserve caller options (including isolated test schemas) alongside bounded SQL waits.
database_url = database_url.update_query_dict(
    {"options": f"{database_url.query.get('options', '')} -c statement_timeout=30000 -c lock_timeout=5000"}
)
engine = create_engine(
    database_url,
    hide_parameters=True,
    pool_pre_ping=True,
    pool_timeout=5,
    connect_args={"connect_timeout": 5},
)

configure_sql_logging(engine)


def get_session() -> Iterator[Session]:
    with Session(engine) as session:
        yield session
