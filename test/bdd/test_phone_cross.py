# BDD, medium: resetting the link and connecting back by address needs the iPad to answer WHOAMI,
# so the verdict spans two machines. It also restores the binding it clears — later device checks
# need a target.

import pytest
from pytest_bdd import scenarios

scenarios("features/phone_cross.feature")

pytestmark = [pytest.mark.medium,
              # `real`: "reset, then scan" is 254 UDP broadcasts on the phone's own interface.
              # An emulator's NAT drops them, so this verdict may only come from a handset.
              pytest.mark.real]
