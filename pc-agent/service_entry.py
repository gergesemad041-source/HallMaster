"""PyInstaller entrypoint for HallMasterService.exe."""

import sys
from hallmaster.service_win import main

if __name__ == "__main__":
    sys.exit(main())
