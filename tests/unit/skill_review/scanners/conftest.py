"""Conftest for scanner tests.

Sets up environment to allow running unit tests without a full
application/database setup. The import chain through
`plugins_market.services.__init__.py` requires DB env vars to be set.
"""
import os

os.environ.setdefault("MARKET_DB_URL", "mysql+pymysql://root:root@localhost:3306/test")
os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://root:root@localhost:3306/test")
