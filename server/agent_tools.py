"""Read-only tools exposed to the phone's local coordinator."""
import html
import json
import os
import re
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener


MAX_BYTES = 256 * 1024
SEARCH = "https://api.search.brave.com/res/v1/web/search"


class ConnectorError(Exception):
    pass


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def feeds():
    """Only the operator defines destinations and which credentials they receive."""
    try:
        items = json.loads(os.getenv("AGENT_FEEDS") or "{}")
        if not isinstance(items, dict) or len(items) > 8:
            raise ValueError
        for name, config in items.items():
            if not re.fullmatch(r"[a-z][a-z0-9_-]{0,23}", name):
                raise ValueError
            url = urlsplit(config["url"])
            if url.scheme != "https" or not url.hostname or url.username or url.password or url.fragment:
                raise ValueError
            label = config["label"]
            if not isinstance(label, str) or not 1 <= len(label.strip()) <= 60:
                raise ValueError
            if "bearer" in config and not isinstance(config["bearer"], str):
                raise ValueError
        return items
    except (ValueError, TypeError, KeyError, AttributeError) as exc:
        raise ConnectorError("Invalid AGENT_FEEDS configuration.") from exc


def catalog():
    return {"search": bool(os.getenv("BRAVE_SEARCH_API_KEY")),
            "feeds": [{"id": name, "label": spec["label"]} for name, spec in feeds().items()]}


def read_json(url, headers):
    request = Request(url, headers={"Accept": "application/json", **headers})
    try:
        with build_opener(NoRedirect()).open(request, timeout=12) as response:
            data = response.read(MAX_BYTES + 1)
        if len(data) > MAX_BYTES:
            raise ConnectorError("The provider response exceeded the size limit.")
        return json.loads(data)
    except (OSError, ValueError, RecursionError) as exc:
        raise ConnectorError("The provider did not return a usable response.") from exc


def search(query):
    key = os.getenv("BRAVE_SEARCH_API_KEY")
    if not key:
        raise ConnectorError("Web search is not configured.")
    query = query.strip()
    if not 1 <= len(query) <= 240:
        raise ValueError("Enter a search query of 1 to 240 characters.")
    result = read_json(SEARCH + "?" + urlencode({"q": query, "count": 3, "text_decorations": "false"}),
                       {"X-Subscription-Token": key})
    try:
        rows = result.get("web", {}).get("results", [])
        if not isinstance(rows, list):
            raise TypeError
        sources = []
        for row in rows[:3]:
            url = row["url"]
            if urlsplit(url).scheme not in ("https", "http") or len(url) > 1024:
                continue
            sources.append({"title": html.unescape(row["title"])[:120], "url": url,
                            "excerpt": html.unescape(row.get("description", ""))[:300]})
        return {"sources": sources}
    except (TypeError, AttributeError, KeyError, ValueError) as exc:
        raise ConnectorError("Unexpected search result format.") from exc


def read_feed(name):
    spec = feeds().get(name)
    if spec is None:
        raise KeyError(name)
    headers = {"Authorization": "Bearer " + spec["bearer"]} if spec.get("bearer") else {}
    data = json.dumps(read_json(spec["url"], headers), ensure_ascii=False, separators=(",", ":"))
    return {"text": data[:1800], "truncated": len(data) > 1800}
