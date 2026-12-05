import importlib.util
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

@unittest.skipUnless(importlib.util.find_spec("fastapi") and importlib.util.find_spec("httpx"),"Requires FastAPI and httpx")
class ApiTests(unittest.TestCase):
    def test_agent_routes_require_token_and_use_fixed_sources(self):
        from fastapi.testclient import TestClient
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, {"APP_TOKEN":"test-agent",
                "DB_PATH":str(Path(tmp)/"agent.db"), "BRAVE_SEARCH_API_KEY":"key",
                "AGENT_FEEDS":'{"sample":{"label":"Sample","url":"https://example.org/data"}}'}):
            import main
            with TestClient(main.app) as client:
                for path in ("/v1/agent/tools", "/v1/agent/feeds/sample"):
                    self.assertEqual(client.get(path).status_code, 401)
                self.assertEqual(client.post("/v1/agent/search", json={"query":"test"}).status_code, 401)
                client.headers.update({"Authorization":"Bearer test-agent"})
                self.assertEqual(client.get("/v1/agent/tools").json()["feeds"], [{"id":"sample","label":"Sample"}])
                self.assertEqual(client.get("/v1/agent/feeds/unknown").status_code, 404)
                self.assertEqual(client.post("/v1/agent/search", json={"query":" "}).status_code, 422)
                with patch("agent_tools.read_json", return_value={"value":4}):
                    self.assertEqual(client.get("/v1/agent/feeds/sample").json()["text"], '{"value":4}')
                with patch("agent_tools.read_json", return_value={"web":{"results":[]}}):
                    self.assertEqual(client.post("/v1/agent/search", json={"query":"test"}).json(), {"sources":[]})

    def test_api_preferences_and_archive(self):
        from fastapi.testclient import TestClient
        with tempfile.TemporaryDirectory() as tmp,patch.dict(os.environ,{"APP_TOKEN":"integration-test","DB_PATH":str(Path(tmp)/"test.db")}):
            import main
            from engine import Store
            with patch.object(main,"store",Store(os.environ["DB_PATH"])):
                with TestClient(main.app) as client:
                    self.assertEqual(client.get("/v1/preferences").status_code,401)
                    client.headers.update({"Authorization":"Bearer integration-test"})
                    p=client.get("/v1/preferences").json()
                    p["schedule"]["weather"]["time"]="11:18"
                    self.assertEqual(client.put("/v1/preferences",json=p).status_code,200)
                    self.assertEqual(client.get("/v1/preferences").json()["schedule"]["weather"]["time"],"11:18")
                    activity=dict(title="Bench log",time="15:00",enabled=True,notify=False,
                                  weekdays=[1,3,5],prompts=["Hypothesis","Measurement"])
                    p["schedule"]["activity-bench"]=activity
                    self.assertEqual(client.put("/v1/preferences",json=p).status_code,200)
                    self.assertEqual(client.get("/v1/preferences").json()["schedule"]["activity-bench"],activity)
                    for bad in ({"weekdays":[]},{"weekdays":[1,1]},{"weekdays":[0]},{"prompts":["  "]}):
                        p["schedule"]["activity-bench"]={**activity,**bad}
                        self.assertEqual(client.put("/v1/preferences",json=p).status_code,422)
                    p["schedule"]["activity-bench"]=activity
                    self.assertEqual(client.post("/v1/days/2000-01-01/refresh/weather").status_code,409)
                    p["swimEnd"]=p["swimStart"]
                    self.assertEqual(client.put("/v1/preferences",json=p).status_code,422)

