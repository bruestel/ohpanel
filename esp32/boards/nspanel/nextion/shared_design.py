"""Where the design both panel families share is: shared/design (the fonts, the icons and OHpanel's own, the weather
icons and their codes). Importing this makes its own_icons.py importable."""

import os
import sys

DESIGN = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "..", "..", "shared", "design"))
sys.path.insert(0, DESIGN)
