# BDD, small: the iPad alone decides. No phone, no network peer involved — a red one means the
# iPad's own pick / persist / repaint path broke, and nothing else needs to be suspected.
#
# Steps live in conftest.py so this module and test_theme_cross.py share one vocabulary.

import pytest
from pytest_bdd import scenarios

scenarios("features/theme_local.feature")

pytestmark = pytest.mark.small
