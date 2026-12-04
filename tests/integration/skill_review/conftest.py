"""Conftest for skill_review integration tests.

Sets up environment to allow running integration tests without a full
application/database setup.
"""
import os

os.environ.setdefault("MARKET_DB_URL", "mysql+pymysql://root:root@localhost:3306/test")
os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://root:root@localhost:3306/test")
