# BDD, medium: two machines. The verdict spans the iPad (sender) and the phone (receiver), so the
# failure message has to say which end broke — both probes are read, neither log is trusted alone.
#
# Steps live in conftest.py so this module and test_theme_local.py share one vocabulary.

import pytest
from pytest_bdd import scenarios

scenarios("features/theme_cross.feature")

pytestmark = [pytest.mark.medium,
              # Two machines on the same LAN. An emulator reaches the iPad for a unicast packet,
              # but its NAT drops the broadcast a freshly started end depends on, so a red there
              # would blame the code for the network. Run it on the handset.
              pytest.mark.real]
