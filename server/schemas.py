from datetime import datetime
from typing import Annotated, Literal
from uuid import UUID

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, field_validator, model_validator


ShortText = Annotated[str, Field(min_length=1, max_length=160)]
Notes = Annotated[str, Field(max_length=2000)]


class WireModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Credentials(WireModel):
    username: str = Field(pattern=r"^[a-zA-Z0-9][a-zA-Z0-9_.-]{2,31}$")
    password: str = Field(min_length=12, max_length=128, repr=False)


class Token(WireModel):
    account_id: UUID
    username: str
    access_token: str = Field(repr=False)
    expires_at: datetime
    display_name: str | None = None


class Profile(WireModel):
    display_name: str | None = Field(default=None, max_length=80)

    @field_validator("display_name")
    @classmethod
    def clean_display_name(cls, value: str | None) -> str | None:
        name = (value or "").strip() or None
        if name is not None and any(ord(character) < 32 or 127 <= ord(character) <= 159 for character in name):
            raise ValueError("invalid display name")
        return name


class Registration(Credentials, Profile):
    consent_accepted: bool = Field(default=False, strict=True)
    consent_version: str | None = Field(default=None, max_length=64)


class Vehicle(WireModel):
    id: UUID
    make: ShortText
    model: ShortText
    year: int | None = Field(default=None, ge=1886, le=2200)
    engine_type: ShortText | None = None
    engine_displacement_liters: float | None = Field(default=None, gt=0, allow_inf_nan=False)
    notes: Notes | None = None
    body: Literal["SEDAN", "HATCHBACK", "WAGON", "SUV", "PICKUP", "COUPE", "MINIVAN"] | None = None
    paint: Literal["BLUE", "SILVER", "GRAPHITE", "WHITE", "RED", "GREEN"] | None = None
    created_at_utc: AwareDatetime
    updated_at_utc: AwareDatetime


class DiagnosticSession(WireModel):
    id: UUID
    car_id: UUID
    started_at_utc: AwareDatetime
    ended_at_utc: AwareDatetime | None = None
    duration_ms: int | None = Field(default=None, ge=0)
    status: Literal["created", "recorded", "incomplete", "quality_failed", "processed", "diagnosed", "failed"]
    schema_version: ShortText
    pipeline_version: ShortText | None = None
    notes: Notes | None = None

    @model_validator(mode="after")
    def check_timestamps(self):
        if self.ended_at_utc is not None and self.ended_at_utc < self.started_at_utc:
            raise ValueError("session ends before it starts")
        return self


class DiagnosticResult(WireModel):
    id: UUID
    session_id: UUID
    status: Literal["completed", "unknown", "insufficient_data", "model_unavailable", "processing_error"]
    class_id: ShortText | None = None
    class_name: ShortText | None = None
    confidence: float | None = Field(default=None, ge=0, le=1, allow_inf_nan=False)
    quality_status: ShortText
    reason_code: ShortText | None = None
    model_id: ShortText | None = None
    model_version: ShortText | None = None
    pipeline_version: ShortText | None = None
    created_at_utc: AwareDatetime
    warning: Notes


class History(WireModel):
    cars: list[Vehicle] = Field(default_factory=list, max_length=250)
    sessions: list[DiagnosticSession] = Field(default_factory=list, max_length=5_000)
    results: list[DiagnosticResult] = Field(default_factory=list, max_length=10_000)

    @model_validator(mode="after")
    def check_relationships(self):
        car_ids = {row.id for row in self.cars}
        session_ids = {row.id for row in self.sessions}
        result_ids = {row.id for row in self.results}
        if any(len(ids) != len(rows) for ids, rows in (
            (car_ids, self.cars), (session_ids, self.sessions), (result_ids, self.results),
        )):
            raise ValueError("repeated history ID")
        if any(row.car_id not in car_ids for row in self.sessions):
            raise ValueError("session references an unknown vehicle")
        if any(row.session_id not in session_ids for row in self.results):
            raise ValueError("result references an unknown session")
        return self


class HistoryVersion(WireModel):
    revision: int = Field(ge=0)
    history: History
