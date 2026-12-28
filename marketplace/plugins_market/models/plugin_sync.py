# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Persistent coordination for the official plugin repository."""
from sqlalchemy import BigInteger, Column, JSON, MetaData, String, Text, UniqueConstraint
from sqlalchemy.dialects.mysql import VARCHAR

from .base import Base

# Git paths are case-sensitive even when the database defaults to a CI collation.
_path = String(512).with_variant(VARCHAR(512, collation="utf8mb4_bin"), "mysql")


class PluginSyncBase(Base):
    """Keep optional DDL out of the marketplace's mandatory create_all."""
    __abstract__ = True
    metadata = MetaData()


class PluginSyncSource(PluginSyncBase):
    """Admin-managed sources. The key survives later Webhook configuration."""
    __tablename__ = "plugin_sync_source"

    source_key = Column(String(64), primary_key=True)
    repo = Column(String(255), nullable=False, unique=True)
    repo_url = Column(String(280), nullable=False)
    branch = Column(String(256), nullable=False, default="", server_default="")
    project_id = Column(String(19), unique=True)
    directories = Column(JSON, nullable=False)
    initial_sha = Column(String(40), nullable=False)
    encrypted_secret = Column(Text)


class PluginSyncState(PluginSyncBase):
    __tablename__ = "plugin_sync_state"

    source_key = Column(String(64), primary_key=True)
    repo = Column(String(255), nullable=False)
    cursor = Column(String(40))
    operation_id = Column(String(32))
    trigger = Column(String(16))
    requested_by = Column(String(64))
    status = Column(String(24), nullable=False, default="idle")
    pending = Column(BigInteger, nullable=False, default=0)
    owner = Column(String(32))
    expires = Column(BigInteger)
    next_daily = Column(BigInteger, nullable=False)
    completed = Column(BigInteger)
    report = Column(JSON)


class PluginSyncPR(PluginSyncBase):
    __tablename__ = "plugin_sync_pr"

    source_key = Column(String(64), primary_key=True)
    iid = Column(BigInteger, primary_key=True)
    delivery = Column(String(128))
    head = Column(String(40))
    merge_sha = Column(String(40))
    status = Column(String(24), nullable=False, default="pending")


class PluginSyncBinding(PluginSyncBase):
    __tablename__ = "plugin_sync_binding"

    source_key = Column(String(64), primary_key=True)
    source_path = Column(_path, primary_key=True)
    asset_id = Column(String(64), nullable=False, unique=True)


class PluginSyncItem(PluginSyncBase):
    __tablename__ = "plugin_sync_item"
    __table_args__ = (UniqueConstraint("source_key", "merge_sha", "source_path", name="uk_plugin_change"),)

    source_key = Column(String(64), primary_key=True)
    iid = Column(BigInteger, primary_key=True)
    source_path = Column(_path, primary_key=True)
    merge_sha = Column(String(40), nullable=False)
    asset_id = Column(String(64))
    name = Column(String(128))
    version = Column(String(32))
    status = Column(String(32), nullable=False)
    reason = Column(String(160))
