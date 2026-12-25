#!/usr/bin/env python3
"""Entrypoint for XM5 Connect Windows Desktop Companion.

Examples:
    python run_desktop.py serve --demo
    python run_desktop.py connect --ws ws://192.168.1.100:18556
    python run_desktop.py status
    python run_desktop.py nc
    python run_desktop.py amb 12
"""

from __future__ import annotations

import sys

from xm5_desktop.cli import main

if __name__ == "__main__":
    sys.exit(main())
