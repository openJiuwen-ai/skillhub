# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

from indexing.bm25.index import build_bm25_index
from retrieval.lexical.bm25 import BM25Document, BM25Finder, BM25FinderConfig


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
