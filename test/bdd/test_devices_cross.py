# BDD, medium: the pad cards on the iPad are a consequence of the phone still sending. Two machines,
# so a red one has two ends to blame — the phone's sender or the iPad's offline rule.
#
# Steps live in conftest.py so this module shares one vocabulary with the theme ones.

import pytest
from pytest_bdd import scenarios

scenarios("features/devices_cross.feature")

pytestmark = [pytest.mark.medium,
              # `real`: the iPad has a heartbeat to lose, and it loses it to an emulator's NAT just
              # as readily as a scenario could. See `test_theme_cross.py`.
              pytest.mark.real]
