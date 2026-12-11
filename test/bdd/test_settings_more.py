# BDD, small: the settings page beyond the language switch — clearing the event stream.
# One iPad settles it; the verdict comes from the probe (logCount), not from "the press was delivered".

import pytest
from pytest_bdd import scenarios

scenarios("features/settings_more.feature")

pytestmark = pytest.mark.small
