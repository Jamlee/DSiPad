# BDD, small: the settings page beyond the language switch — the relay toggle and clearing the
# event stream. One iPad settles both; the verdict comes from the probe (relay / logCount), not
# from "the press was delivered".

import pytest
from pytest_bdd import scenarios

scenarios("features/settings_more.feature")

pytestmark = pytest.mark.small
