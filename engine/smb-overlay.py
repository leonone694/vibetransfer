"""Build-time overlay for rclone's SMB dial site."""
import json
import sys
from pathlib import Path

source = Path(sys.argv[1]) / "backend/smb/connpool.go"
target = Path("overlay/connpool.go").absolute()
target.parent.mkdir(exist_ok=True)
original = source.read_text()
dial = "tconn, err := dialer.DialContext(ctx, network, addr)"
if original.count(dial) != 1:
    raise RuntimeError("Check SMB dialer after rclone upgrade")
target.write_text(original.replace('import (', 'import (\n\t"github.com/rclone/rclone/lib/proxy"').replace(dial, """
    var tconn net.Conn
    if endpoint := os.Getenv("VIBE_SMB_SOCKS"); endpoint != "" {
        tconn, err = proxy.SOCKS5Dial(network, addr, endpoint, dialer)
    } else {
        tconn, err = dialer.DialContext(ctx, network, addr)
    }"""))
Path("overlay.json").write_text(json.dumps({"Replace": {str(source): str(target)}}))
