import json
import os
import socket
from typing import Annotated, Literal
from urllib.error import HTTPError, URLError
from urllib.request import HTTPRedirectHandler, Request, build_opener

from pydantic import Field, StringConstraints, ValidationError, model_validator

from server.schemas import WireModel


ClassId = Literal["healthy", "misfire", "tappet_issue", "belt_issue", "intake_air_leak", "exhaust_leak"]
Score = Annotated[float, Field(ge=0, le=1, allow_inf_nan=False)]
Energy = Annotated[float, Field(ge=-20, le=0, allow_inf_nan=False)]
ModelId = Annotated[str, StringConstraints(pattern=r"^[a-zA-Z0-9][a-zA-Z0-9_.:/-]{1,159}$")]
POLZA_URL = "https://polza.ai/api/v1/chat/completions"
MAX_RESPONSE_BYTES = 64 * 1024


class AcousticSummary(WireModel):
    pipeline: Literal["acoustic-summary-v1"]
    band_edges_hz: list[int] = Field(min_length=29, max_length=29)
    mean_log_relative_energy: list[Energy] = Field(min_length=28, max_length=28)
    window_scores: list[dict[ClassId, Score]] = Field(min_length=2, max_length=3)

    @model_validator(mode="after")
    def check_summary(self):
        if (self.band_edges_hz[0] < 0 or self.band_edges_hz[-1] > 8100 or
                any(left >= right for left, right in zip(self.band_edges_hz, self.band_edges_hz[1:]))):
            raise ValueError("invalid frequency boundaries")
        for scores in self.window_scores:
            if not {"healthy", "misfire"} <= scores.keys() or abs(sum(scores.values()) - 1.0) > 0.01:
                raise ValueError("invalid local model distribution")
            if scores.keys() != self.window_scores[0].keys():
                raise ValueError("inconsistent model classes")
        return self

    def supported_class(self) -> str | None:
        # A paid diagnostic must have a repeated candidate across the usable windows.
        votes = []
        for scores in self.window_scores:
            best, second, *_ = sorted(scores, key=scores.get, reverse=True)
            votes.append(best if scores[best] > scores[second] else None)
        return next((vote for vote in votes if vote is not None and votes.count(vote) > len(votes) / 2), None)


class PolzaAnswer(WireModel):
    class_id: ClassId | None
    explanation: str = Field(min_length=1, max_length=360)


class PolzaResult(PolzaAnswer):
    model: ModelId


class PolzaError(Exception):
    def __init__(self, status: int, code: str):
        self.status = status
        self.code = code
        super().__init__(code)


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class PolzaClient:
    def __init__(self, api_key: str, model: str):
        if not api_key or not model or len(model) > 160:
            raise ValueError("Invalid Polza configuration")
        self.api_key = api_key
        self.model = model
        self.http = build_opener(NoRedirect())

    @classmethod
    def from_env(cls):
        key = os.getenv("POLZA_AI_API_KEY", "").strip()
        return cls(key, os.getenv("POLZA_MODEL", "openai/gpt-4.1-mini").strip()) if key else None

    def analyze(self, summary: AcousticSummary, candidate: str) -> PolzaResult:
        body = {
            "model": self.model,
            "temperature": 0.1,
            "max_completion_tokens": 400,
            "response_format": {"type": "json_object"},
            "messages": [
                {"role": "system", "content": (
                    "Ты проверяешь акустическую гипотезу о двигателе по агрегированным числам. "
                    "Аудио, обороты и информация об автомобиле отсутствуют. "
                    "Локальные оценки получены на ограниченном наборе и могут ошибаться. "
                    "Допустимый ответ JSON с двумя полями: class_id (строка с переданным candidate "
                    "или null при недостаточных или противоречивых данных) и explanation "
                    "(короткое пояснение по-русски, не более 280 символов). "
                    "Не придумывай слышимые звуки, измерения, проценты или причину неисправности. "
                    "Не давай указаний по ремонту и не называй класс, которого нет в candidate."
                )},
                {"role": "user", "content": json.dumps({
                    "candidate": candidate,
                    **summary.model_dump(mode="json"),
                }, ensure_ascii=False)},
            ],
        }
        request = Request(POLZA_URL, data=json.dumps(body).encode("utf-8"), headers={
            "Authorization": f"Bearer {self.api_key}",
            "Content-Type": "application/json",
            "Accept": "application/json",
        })
        try:
            with self.http.open(request, timeout=16) as response:
                payload = response.read(MAX_RESPONSE_BYTES + 1)
        except HTTPError as error:
            if error.code == 429:
                raise PolzaError(429, "POLZA_RATE_LIMIT") from None
            if error.code in {401, 402, 403}:
                raise PolzaError(503, "POLZA_PROVIDER_UNAVAILABLE") from None
            raise PolzaError(502, "POLZA_PROVIDER_ERROR") from None
        except (TimeoutError, socket.timeout):
            raise PolzaError(504, "POLZA_TIMEOUT") from None
        except URLError as error:
            if isinstance(error.reason, TimeoutError):
                raise PolzaError(504, "POLZA_TIMEOUT") from None
            raise PolzaError(502, "POLZA_PROVIDER_ERROR") from None
        except OSError:
            raise PolzaError(502, "POLZA_PROVIDER_ERROR") from None

        try:
            if len(payload) > MAX_RESPONSE_BYTES:
                raise ValueError("provider response too large")
            choice = json.loads(payload)["choices"][0]
            if choice.get("finish_reason") != "stop":
                raise ValueError("incomplete response")
            answer = PolzaAnswer.model_validate_json(choice["message"]["content"])
        except (ValueError, KeyError, TypeError, IndexError, AttributeError, ValidationError):
            raise PolzaError(502, "POLZA_INVALID_RESPONSE") from None
        if answer.class_id is not None and answer.class_id != candidate:
            answer = PolzaAnswer(class_id=None, explanation="Ответ не совпал с признаками в проверенных фрагментах.")
        return PolzaResult(**answer.model_dump(), model=self.model)
