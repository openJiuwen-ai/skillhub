# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

from pathlib import Path
from unittest.mock import patch

import pytest
from indexing.bm25.index import build_bm25_index
from models.retrieval import FinderNode
from retrieval.io.loading import LoadedFinderIndex
from retrieval.lexical.bm25 import BM25Document, BM25Finder, BM25FinderConfig
from retrieval.service.models import RetrievalMethod, SearchConfig
from retrieval.service.retriever import Retriever


def test_indexed_skill_prefix_search():
    documents = [
        BM25Document(name, name, name)
        for name in ("symphony-skill", "SymPy", "asymphony", "unrelated")
    ]
    finder = BM25Finder.from_index(index=build_bm25_index(documents=documents))
    assert {hit.payload for hit in finder.retrieve_top_k(query="SyMp").hits} == {"symphony-skill", "SymPy"}
    assert [hit.payload for hit in finder.retrieve_top_k(query="symphony").hits] == ["symphony-skill"]
    assert not finder.retrieve_top_k(query="mphon").hits


def test_prefix_counts_as_one_query_term():
    finder = BM25Finder(
        documents=[BM25Document("a", "a", "symphony sympy"), BM25Document("b", "b", "music symphony")],
        config=BM25FinderConfig(min_query_term_matches=2),
    )
    assert [hit.payload for hit in finder.retrieve_top_k(query="music symp").hits] == ["b"]


@pytest.mark.parametrize(("query", "exact", "partial"), [
    ("symphony's", "symphony s", "symphony skill"),
    ("v1.5", "v1 5", "v1 512"),
    ("s", "s", "symphony"),
])
def test_single_character_tail_only_matches_exactly(query, exact, partial):
    finder = BM25Finder(
        documents=[BM25Document("a", "a", exact), BM25Document("b", "b", partial)],
        config=BM25FinderConfig(min_query_term_matches=2),
    )
    assert [hit.payload for hit in finder.retrieve_top_k(query=query).hits] == ["a"]


def test_loaded_retriever_reuses_prefix_index_with_per_query_thresholds():
    docs = [BM25Document("a", "a", "symphony"), BM25Document("b", "b", "symbol")]
    index = LoadedFinderIndex(
        index_dir=Path("."), tree_root=FinderNode("ROOT", "ROOT"), choices=(), catalog_records=(),
        bm25_index=build_bm25_index(documents=docs),
    )
    with patch.object(BM25Finder, "from_index", wraps=BM25Finder.from_index) as load:
        retriever = Retriever(loaded_index=index)
        config = SearchConfig(method=RetrievalMethod.BM25, top_k=2)
        assert set(retriever.search("sy", config=config)) == {"a", "b"}
        strict = SearchConfig(method=RetrievalMethod.BM25, top_k=2, bm25_min_score=1000)
        assert retriever.search("symp", config=strict) == []
        assert retriever.search("symp", config=config) == ["a"]
        load.assert_called_once()
