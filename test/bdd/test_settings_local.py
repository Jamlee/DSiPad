# BDD, small: the settings page on the iPad alone. No phone involved — a red one means the
# iPad's own "control → setter → rebuild → persisted value" path broke.
#
# Steps live in conftest.py so this module and the theme modules share one vocabulary.

import pytest
from pytest_bdd import scenarios

scenarios("features/settings_local.feature")

pytestmark = pytest.mark.small
