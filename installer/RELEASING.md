# Releasing a new version of Server Haven

Installed copies update themselves from the **latest GitHub release** of this repository. They look when the program starts
(at most once a day, switchable off) and when the user presses **Check for updates**, and install the release's `.msi` over
the old version. So publishing a release is what makes an update available, and nothing else is needed.

## Steps

1. Change the number in `src/serverhaven/core/version.txt` (three numbers, e.g. `1.1.0`) and commit it.
2. Build the installer:

   ```powershell
   .\installer\build-installer.ps1 -WixDir <folder with candle.exe and light.exe, if WiX isn't on the PATH>
   ```

   The result is `out\installer\ServerHaven-<version>.msi`.
3. On GitHub, create a **release** (not just a tag) for this version:
   - tag: `v<version>`, for example `v1.1.0` (the number is what is compared, so it has to be higher than the last one);
   - attach `ServerHaven-<version>.msi` as a file of the release;
   - the release notes are shown to users in the "update available" window, so write what changed.

   With the GitHub CLI: `gh release create v1.1.0 out\installer\ServerHaven-1.1.0.msi --title "Server Haven 1.1.0" --notes "What changed"`

## Linux packages

Publishing the release also builds the Linux packages: `.github/workflows/linux-installer.yml` runs on GitHub's Linux machines
(jpackage can only make a Linux package on Linux, so this can't be done from Windows) and attaches a `.deb` (Debian, Ubuntu,
Mint), an `.rpm` (Fedora, openSUSE) and a portable `.tar.gz` (any distribution) to the release a few minutes later. Nothing extra
has to be done per release, except:

- The tag must be `v<version.txt>`; the workflow stops with an error if they differ.
- Once, add the CurseForge key as a repository secret named `CURSEFORGE_API_KEY` (Settings > Secrets and variables > Actions).
  Without it the Linux packages are built without the built-in key.
- To try the build without a release, use **Run workflow** on the Actions tab (the packages are kept as downloads of that run),
  or run `bash installer/build-linux.sh` on a Linux machine with JDK 26 (`--help` lists the options).

Linux users install with `sudo apt install ./serverhaven_<version>-1_amd64.deb` or `sudo dnf install ./serverhaven-<version>-1.x86_64.rpm`
and start Server Haven from the applications menu (or `/opt/serverhaven/bin/ServerHaven`). Copies on Linux can't update themselves:
the update window offers the release page and the user installs the newer package. The program only ever looks for the `.msi`, so the
Linux files on a release don't affect updates on Windows.

## What the program accepts

- Only the repository's **latest full release** counts. Drafts and pre-releases are ignored, and so is a tag that isn't a version
  number.
- The file has to end in `.msi` and be hosted on github.com (GitHub's own download address). If GitHub lists a SHA-256 digest
  for it, the download is checked against it, and its size is always checked.
- Users on the same or a newer version are told they are up to date. There is no way to push a downgrade.
- The repository's releases have to be **public**, because installed copies read them without logging in. A private repository
  answers "not found", and Check for updates then says that nothing has been published.
- The built-in CurseForge key (`src/serverhaven/core/curseforge.key`, which is not in git) has to be present when building, or the
  installer will have no key.

## Good to know

- The installer is not code-signed, so Windows may show "Unknown publisher" when someone installs it by hand. An update started from
  inside the program runs Windows' own `msiexec` with a permission prompt (UAC); what that prompt says about the publisher has not
  been looked at on a real install yet.
- Never change the upgrade code in `build-installer.ps1`; it is how Windows knows a new installer replaces an old install.
- A copy that wasn't put there by the installer (run from a jar) can't update itself; its update window offers the release page.
