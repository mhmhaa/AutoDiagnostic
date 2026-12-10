"""Loopback-only test server. This module is excluded from the production image."""

from server.app import create_app
from server.polza import PolzaResult


class FixturePolza:
    model = "test/polza-fixture"

    def analyze(self, summary, candidate):
        return PolzaResult(model=self.model, class_id=None, explanation="Тестовый ответ API.")


def create_fixture_app():
    return create_app(polza=FixturePolza())
