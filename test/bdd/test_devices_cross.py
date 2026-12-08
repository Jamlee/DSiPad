# BDD, medium: the pad cards on the iPad are a consequence of the phone still sending. Two machines,
# so a red one has two ends to blame — the phone's sender or the iPad's offline rule.
#
# Steps live in conftest.py so this module shares one vocabulary with the theme ones.

import pytest
from pytest_bdd import scenarios

scenarios("features/devices_cross.feature")

pytestmark = pytest.mark.medium
