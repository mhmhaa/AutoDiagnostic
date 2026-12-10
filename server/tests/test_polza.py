import json
import unittest
from unittest.mock import Mock, mock_open
from urllib.error import HTTPError

from pydantic import ValidationError

from server.polza import AcousticSummary, PolzaClient, PolzaError


def summary_fixture():
    return {
        "pipeline": "acoustic-summary-v1",
        "band_edges_hz": list(range(16, 16 + 29 * 25, 25)),
        "mean_log_relative_energy": [-4.0] * 28,
        "window_scores": [
            {"healthy": 0.1, "misfire": 0.9},
            {"healthy": 0.2, "misfire": 0.8},
        ],
    }


class PolzaClientTest(unittest.TestCase):
    def setUp(self):
        self.client = PolzaClient("mock-key", "openai/gpt-4.1-mini")
        self.client.http = Mock()
        self.summary = AcousticSummary.model_validate(summary_fixture())

    def reply(self, answer, finish_reason="stop"):
        payload = {"choices": [{"finish_reason": finish_reason, "message": {"content": json.dumps(answer)}}]}
        self.client.http.open = mock_open(read_data=json.dumps(payload).encode())

    def test_gateway_only_sends_summary_and_accepts_matching_hypothesis(self):
        self.reply({"class_id": "misfire", "explanation": "Тестовый ответ API."})
        result = self.client.analyze(self.summary, "misfire")
        self.assertEqual(result.class_id, "misfire")
        request = self.client.http.open.call_args.args[0]
        self.assertEqual(request.full_url, "https://polza.ai/api/v1/chat/completions")
        self.assertEqual(request.get_header("Authorization"), "Bearer mock-key")
        payload = json.loads(request.data)
        self.assertEqual(payload["response_format"], {"type": "json_object"})
        self.assertEqual(json.loads(payload["messages"][1]["content"]),
                         {"candidate": "misfire", **summary_fixture()})

    def test_invalid_or_inconsistent_responses_do_not_produce_a_class(self):
        self.reply({"class_id": "belt_issue", "explanation": "Тестовый ответ API."})
        self.assertIsNone(self.client.analyze(self.summary, "misfire").class_id)
        self.reply({"class_id": "misfire", "explanation": "Тестовый ответ API."}, finish_reason="length")
        with self.assertRaisesRegex(PolzaError, "POLZA_INVALID_RESPONSE"):
            self.client.analyze(self.summary, "misfire")
        self.client.http.open = Mock(side_effect=HTTPError("", 429, "", {}, None))
        with self.assertRaisesRegex(PolzaError, "POLZA_RATE_LIMIT"):
            self.client.analyze(self.summary, "misfire")

    def test_summary_rejects_audio_and_incomplete_scores(self):
        with self.assertRaises(ValidationError):
            AcousticSummary.model_validate({**summary_fixture(), "audio_url": "test-field"})
        with self.assertRaises(ValidationError):
            AcousticSummary.model_validate({**summary_fixture(), "window_scores": [{}, {}]})
        disagreeing = AcousticSummary.model_validate({**summary_fixture(), "window_scores": [
            {"healthy": 0.1, "misfire": 0.9},
            {"healthy": 0.8, "misfire": 0.2},
        ]})
        self.assertIsNone(disagreeing.supported_class())
