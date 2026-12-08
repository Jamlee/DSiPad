# BDD, medium: two machines. The verdict spans the iPad (sender) and the phone (receiver), so the
# failure message has to say which end broke — both probes are read, neither log is trusted alone.
#
# Steps live in conftest.py so this module and test_theme_local.py share one vocabulary.

import pytest
from pytest_bdd import scenarios

scenarios("features/theme_cross.feature")

pytestmark = pytest.mark.medium
