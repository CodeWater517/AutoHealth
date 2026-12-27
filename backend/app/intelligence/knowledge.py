import json
import math
import os
import re
from collections import Counter
from pathlib import Path

from sqlalchemy import select, text
from sqlalchemy.exc import DBAPIError

from . import gateway
from .models import Item
from .skills import private_input


def terms(s):
    parts = re.findall(r"[a-z0-9]+|[一-鿿]+", s.lower())
    return " ".join(
        word
        for part in parts
        for word in (
            [part]
            if part.isascii() or len(part) == 1
            else [part[i : i + 2] for i in range(len(part) - 1)]
        )
    )


def ingest(db, uid, title, source, pages, *, local_only=False):
    pages = list(pages)
    local_only = local_only or any(
        private_input(value) for value in (title, source, *pages)
    )
    pieces = [
        (i, body[n : n + 1000])
        for i, body in enumerate(pages, 1)
        for n in range(0, len(body), 900)
        if body[n : n + 1000].strip()
    ]
    if not pieces or len(pieces) > 500:
        raise ValueError("invalid document length")
    for offset in range(0, len(pieces), 16):
        batch = pieces[offset : offset + 16]
        vectors = (
            [None] * len(batch) if local_only else gateway.embed([s for _, s in batch])
        )
        for (page, body), vector in zip(batch, vectors, strict=True):
            db.add(
                Item(
                    user_id=uid,
                    category="chunk",
                    keywords=terms(body),
                    embedding=vector if valid_vector(vector) else None,
                    content={
                        "title": title,
                        "source": source,
                        "page": page,
                        "text": body,
                        "model": os.getenv("AI_EMBED_MODEL", "")
                        if valid_vector(vector)
                        else "",
                        "local_only": local_only,
                    },
                )
            )
    db.commit()
    return len(pieces)


def valid_vector(value):
    return (
        isinstance(value, list)
        and 0 < len(value) <= 16000
        and all(
            type(n) in (int, float) and -3.4e38 <= n <= 3.4e38 and math.isfinite(n)
            for n in value
        )
        and any(value)
    )


def semantic_hits(db, uid, vector):
    # A stale/malformed legacy vector must not poison the outer read transaction.
    try:
        with db.begin_nested():
            return db.scalars(
                text("""SELECT id FROM coach_items WHERE user_id=:uid AND category='chunk'
                 AND content->>'model'=:model
                 AND COALESCE(content->>'local_only','false') <> 'true'
                 AND CASE WHEN json_typeof(embedding)='array'
                          THEN json_array_length(embedding)=:dimensions ELSE false END
                 ORDER BY embedding::text::vector <=> CAST(:v AS vector) LIMIT 10"""),
                {
                    "uid": uid,
                    "dimensions": len(vector),
                    "v": json.dumps(vector, allow_nan=False),
                    "model": os.getenv("AI_EMBED_MODEL"),
                },
            ).all()
    except DBAPIError:
        return []


def search(db, uid, query, *, use_embedding=True):
    words = set(terms(query).split())
    if not words:
        return []
    scores = Counter()
    if db.get_bind().dialect.name == "postgresql":
        lexical = db.scalars(
            text("""SELECT id FROM coach_items
          WHERE category='chunk' AND user_id=:uid AND
          to_tsvector('simple',keywords) @@ to_tsquery('simple',:q)
          ORDER BY ts_rank(to_tsvector('simple',keywords),to_tsquery('simple',:q)) DESC, id LIMIT 10"""),
            {"q": " | ".join(sorted(words)[:80]), "uid": uid},
        ).all()
        vector = None
        model = os.getenv("AI_EMBED_MODEL")
        # No reason to send a question to a provider if there is no matching
        # model index (empty database, local notes, or a changed provider).
        if (
            use_embedding
            and model
            and not private_input(query)
            and db.scalar(
                text("""SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname='vector')
            AND EXISTS (SELECT 1 FROM coach_items WHERE user_id=:uid AND category='chunk'
            AND content->>'model'=:model AND json_typeof(embedding)='array'
            AND COALESCE(content->>'local_only','false') <> 'true')"""),
                {"uid": uid, "model": model},
            )
        ):
            try:
                vector = gateway.embed([query])[0]
            except Exception:  # noqa: BLE001 - the optional provider can fail independently
                # Keyword retrieval and local analytics are still available.
                vector = None
        if valid_vector(vector):
            dense = semantic_hits(db, uid, vector)
            for i, key in enumerate(dense):
                scores[key] += 1 / (61 + i)
    else:
        rows = db.scalars(select(Item).filter_by(user_id=uid, category="chunk"))
        counts = Counter(
            {r.id: len(words.intersection(r.keywords.split())) for r in rows}
        )
        lexical = [k for k, n in counts.most_common(10) if n]
    for i, key in enumerate(lexical):
        scores[key] += 1 / (61 + i)
    return [db.get(Item, key).content for key, _ in scores.most_common(4)]


def import_path(path):
    path = Path(path)
    if path.suffix.lower() == ".pdf":
        from pypdf import PdfReader

        return [p.extract_text() or "" for p in PdfReader(path).pages]
    body = path.read_text(encoding="utf8")
    if path.suffix.lower() in (".html", ".htm"):
        from bs4 import BeautifulSoup

        doc = BeautifulSoup(body, "html.parser")
        for tag in doc(["script", "style", "nav"]):
            tag.decompose()
        body = doc.get_text(" ", strip=True)
    return [body]


if __name__ == "__main__":
    import argparse

    from sqlalchemy.orm import Session

    from ..db import get_engine
    from ..models import User

    args = argparse.ArgumentParser(
        description="Import a local PDF, Markdown or saved web page"
    )
    args.add_argument("path", type=Path)
    args.add_argument("--source", required=True)
    args.add_argument(
        "--local-only",
        action="store_true",
        help="never send document text to model providers",
    )
    opts = args.parse_args()
    with Session(get_engine()) as session:
        print(
            ingest(
                session,
                session.query(User).one().id,
                opts.path.stem,
                opts.source,
                import_path(opts.path),
                local_only=opts.local_only,
            )
        )
