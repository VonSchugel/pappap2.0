import io
import json
import os
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

import agent_tools as tools


class AgentToolsTests(unittest.TestCase):
    def test_catalog_exposes_only_public_metadata(self):
        spec = {"releases": {"label": "Releases", "url": "https://example.org/releases", "bearer": "secret"}}
        with patch.dict(os.environ, {"AGENT_FEEDS": json.dumps(spec), "BRAVE_SEARCH_API_KEY": "key"}, clear=True):
            self.assertEqual(tools.catalog(), {"search": True, "feeds": [{"id": "releases", "label": "Releases"}]})
            with patch.object(tools, "read_json", return_value={"version": "two"}) as read:
                self.assertEqual(json.loads(tools.read_feed("releases")["text"]), {"version": "two"})
                read.assert_called_once_with(spec["releases"]["url"], {"Authorization": "Bearer secret"})
                with self.assertRaises(KeyError):
                    tools.read_feed("unconfigured")
                self.assertEqual(read.call_count, 1)

    def test_search_encodes_arguments_and_returns_sources(self):
        result = {"web": {"results": [{"title": "A &amp; B", "url": "https://example.org", "description": "Evidence"},
                                      {"title": "Bad scheme", "url": "file:///oops"}]}}
        with patch.dict(os.environ, {"BRAVE_SEARCH_API_KEY": "key"}), patch.object(tools, "read_json", return_value=result) as read:
            self.assertEqual(tools.search("AI & robotics")["sources"], [{"title": "A & B", "url": "https://example.org", "excerpt": "Evidence"}])
            url, headers = read.call_args.args
            self.assertEqual(parse_qs(urlsplit(url).query)["q"], ["AI & robotics"])
            self.assertEqual(headers, {"X-Subscription-Token": "key"})
            with self.assertRaises(ValueError):
                tools.search("  ")
            read.return_value = {"web": {"results": None}}
            with self.assertRaises(tools.ConnectorError):
                tools.search("new")

    def test_disabled_tools_and_invalid_configuration(self):
        with patch.dict(os.environ, {}, clear=True):
            self.assertEqual(tools.catalog(), {"search": False, "feeds": []})
            with self.assertRaises(tools.ConnectorError):
                tools.search("test")
        for value in ("[]", "invalid", '{"x":{"url":"file:///tmp/file","label":"bad"}}',
                      '{"x":{"url":"https://user:pass@example.com","label":"bad"}}'):
            with self.subTest(value=value), patch.dict(os.environ, {"AGENT_FEEDS": value}):
                with self.assertRaises(tools.ConnectorError):
                    tools.catalog()

    def test_size_limit_and_redirects(self):
        with patch.object(tools, "build_opener") as opener:
            opener.return_value.open.return_value = io.BytesIO(b"x" * (tools.MAX_BYTES + 1))
            with self.assertRaises(tools.ConnectorError):
                tools.read_json("https://example.org", {})
        self.assertIsNone(tools.NoRedirect().redirect_request(None, None, 302, "", {}, "https://other.example"))

    def test_feed_excerpt(self):
        config = {"data": {"url": "https://example.org", "label": "Data"}}
        with patch.dict(os.environ, {"AGENT_FEEDS": json.dumps(config)}), patch.object(tools, "read_json", return_value=["x" * 2400]):
            excerpt = tools.read_feed("data")
            self.assertEqual(len(excerpt["text"]), 1800)
            self.assertTrue(excerpt["truncated"])
