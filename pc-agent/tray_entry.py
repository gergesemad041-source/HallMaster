"""PyInstaller entrypoint for HallMasterTray.exe."""

import sys
from hallmaster.tray_app import main

if __name__ == "__main__":
    sys.exit(main())
