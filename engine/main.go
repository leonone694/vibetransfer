package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"strings"

	_ "github.com/rclone/rclone/backend/ftp"
	_ "github.com/rclone/rclone/backend/local"
	_ "github.com/rclone/rclone/backend/sftp"
	_ "github.com/rclone/rclone/backend/smb"
	_ "github.com/rclone/rclone/backend/webdav"
	"github.com/rclone/rclone/cmd"
	_ "github.com/rclone/rclone/cmd/cat"
	_ "github.com/rclone/rclone/cmd/moveto"
	_ "github.com/rclone/rclone/cmd/obscure"
	_ "github.com/rclone/rclone/cmd/rcd"
	_ "github.com/rclone/rclone/cmd/version"
	"github.com/rclone/rclone/fs"
	"github.com/rclone/rclone/fs/config"
	"github.com/rclone/rclone/fs/config/configmap"
	_ "github.com/rclone/rclone/fs/operations"
	"github.com/rclone/rclone/lib/oauthutil"
)

func requireDriveClient() {
	drive, err := fs.Find("drive")
	if err != nil {
		return
	}
	validate := func(m configmap.Mapper) error {
		for _, key := range []string{"client_id", "client_secret"} {
			if value, _ := m.Get(key); strings.TrimSpace(value) == "" {
				return errors.New("Google Drive 需要自己的 Client ID 和 Client Secret")
			}
		}
		return nil
	}
	configure, connect := drive.Config, drive.NewFs
	drive.Config = func(ctx context.Context, name string, m configmap.Mapper, in fs.ConfigIn) (*fs.ConfigOut, error) {
		if err := validate(m); err != nil {
			return nil, err
		}
		return configure(ctx, name, m, in)
	}
	drive.NewFs = func(ctx context.Context, name, root string, m configmap.Mapper) (fs.Fs, error) {
		if err := validate(m); err != nil {
			return nil, err
		}
		return connect(ctx, name, root, m)
	}
}

func main() {
	requireDriveClient()
	if key := os.Getenv("VIBE_CONFIG_KEY"); key != "" {
		os.Unsetenv("VIBE_CONFIG_KEY")
		if err := config.SetConfigPassword(key); err != nil {
			os.Exit(1)
		}
		oauthutil.OpenURL = func(url string) error {
			_, err := fmt.Fprintln(os.Stderr, "VIBE_AUTH "+url)
			return err
		}
	}
	// Android owns the write end of this pipe. EOF also stops children when
	// Android kills the app before it has a chance to close them normally.
	if os.Getenv("VIBETRANSFER_WATCH_STDIN") == "1" {
		go func() {
			_, _ = io.Copy(io.Discard, os.Stdin)
			os.Exit(125)
		}()
	}
	cmd.Main()
}
