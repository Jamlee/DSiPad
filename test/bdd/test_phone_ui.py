# BDD, small: the phone's home screen acting on itself — the port dialog and the blackout layer.
# One machine decides both, so a red one here is the phone's UI, not the network.
# Steps live in conftest.py so the vocabulary stays in one place.

import pytest
from pytest_bdd import scenarios

scenarios("features/phone_ui.feature")

pytestmark = [pytest.mark.small, pytest.mark.phone]
