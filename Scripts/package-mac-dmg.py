"""Give the Mac drag-to-install disk a Finder icon view and background."""

import sys
from pathlib import Path

from dmgbuild import build_dmg


def main():
    stage, background, result = (Path(argument).resolve() for argument in sys.argv[1:])
    app_name = "Nosce Island.app"
    readme = "安装说明.txt"
    brand_icon = Path(__file__).resolve().parents[1] / "Brand/Nosce-Mac-Installer.icns"
    build_dmg(
        str(result),
        "Nosce Island Installer",
        settings={
            "format": "UDZO",
            "filesystem": "HFS+",
            "files": [str(stage / app_name), str(stage / readme)],
            "symlinks": {"Applications": "/Applications"},
            "hide": [readme],
            "icon": str(brand_icon),
            "background": str(background),
            "window_rect": ((110, 120), (640, 360)),
            "icon_size": 90,
            "text_size": 13,
            "icon_locations": {app_name: (165, 183), "Applications": (475, 183)},
        },
    )


if __name__ == "__main__":
    main()
