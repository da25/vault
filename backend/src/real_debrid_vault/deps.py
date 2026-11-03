from typing import Annotated

from fastapi import Depends
from sqlmodel import Session

from real_debrid_vault.config import Settings, get_settings
from real_debrid_vault.database import get_session

DbSession   = Annotated[Session, Depends(get_session)]
AppSettings = Annotated[Settings, Depends(get_settings)]
